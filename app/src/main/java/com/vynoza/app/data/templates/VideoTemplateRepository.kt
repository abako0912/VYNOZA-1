package com.vynoza.app.data.templates

import android.content.Context
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.vynoza.app.R
import com.vynoza.app.core.studio.EditorTransitionStyle
import com.vynoza.app.core.templates.MAX_RECIPE_SLOTS
import com.vynoza.app.core.templates.TemplateRecipeCodec
import com.vynoza.app.core.templates.VideoTemplateCategory
import com.vynoza.app.core.templates.VideoTemplateRecord
import com.vynoza.app.core.templates.VideoTemplateStatus
import com.vynoza.app.core.templates.VideoTemplateValidator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

interface VideoTemplateSource {
  suspend fun getPublishedTemplates(
    category: VideoTemplateCategory? = null,
    limit: Int = 100,
  ): Result<List<VideoTemplateRecord>>
}

class VideoTemplateRepository internal constructor(
  private val firestoreProvider: () -> FirebaseFirestore,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : VideoTemplateSource {

  constructor(context: Context) : this(
    firestoreProvider = {
      val dbId = context.applicationContext.getString(R.string.firestore_database_id)
      FirebaseFirestore.getInstance(dbId)
    }
  )

  override suspend fun getPublishedTemplates(
    category: VideoTemplateCategory?,
    limit: Int,
  ): Result<List<VideoTemplateRecord>> =
    withContext(ioDispatcher) {
      runCatching {
        val snap =
          firestoreProvider()
            .collection(COLLECTION_VIDEO_TEMPLATES)
            .whereEqualTo("status", VideoTemplateStatus.PUBLISHED.wireValue)
            .limit(limit.coerceIn(1, 200).toLong())
            .get()
            .await()

        snap.documents
          .mapNotNull(::parseDocument)
          .filter { tpl ->
            if (category == null || category == VideoTemplateCategory.FOR_YOU) {
              true
            } else {
              tpl.category == category
            }
          }
          .sortedWith(
            compareByDescending<VideoTemplateRecord> { it.featured }
              .thenByDescending { it.updatedAtMs }
              .thenBy { it.name.lowercase() }
          )
      }
    }

  private fun parseDocument(doc: DocumentSnapshot): VideoTemplateRecord? {
    val name = doc.getString("name")?.trim().orEmpty()
    if (name.isEmpty()) return null
    val status = VideoTemplateStatus.fromWire(doc.getString("status"))
    if (status != VideoTemplateStatus.PUBLISHED) return null
    val slotsJson = doc.getString("slotsJson").orEmpty()
    val recipeJson = doc.getString("recipeJson").orEmpty()
    val decodedRecipe = TemplateRecipeCodec.decode(recipeJson)
    val schemaVersion = (doc.getLong("schemaVersion") ?: if (decodedRecipe != null) 2L else 1L).toInt().coerceIn(1, 2)
    return VideoTemplateRecord(
      templateId = doc.getString("templateId")?.takeIf { it.isNotBlank() } ?: doc.id,
      name = name,
      description = doc.getString("description").orEmpty(),
      category = VideoTemplateCategory.fromWire(doc.getString("category")),
      status = status,
      featured = doc.getBoolean("featured") == true,
      previewVideoUrl = doc.getString("previewVideoUrl").orEmpty(),
      previewVideoPublicId = doc.getString("previewVideoPublicId").orEmpty(),
      coverImageUrl = doc.getString("coverImageUrl").orEmpty(),
      coverImagePublicId = doc.getString("coverImagePublicId").orEmpty(),
      durationMs = (doc.getLong("durationMs") ?: 5_000L).coerceAtLeast(1_000L),
      requiredPhotoCount = (doc.getLong("requiredPhotoCount") ?: 0L).toInt().coerceIn(0, MAX_RECIPE_SLOTS),
      requiredVideoCount = (doc.getLong("requiredVideoCount") ?: 0L).toInt().coerceIn(0, MAX_RECIPE_SLOTS),
      slots = VideoTemplateValidator.decodeSlots(slotsJson),
      effectPresetId = doc.getString("effectPresetId").orEmpty().ifBlank { "none" },
      transitionStyle = EditorTransitionStyle.fromWire(doc.getString("transitionStyle")),
      textPlaceholder = doc.getString("textPlaceholder").orEmpty(),
      musicTrackId = doc.getString("musicTrackId").orEmpty(),
      musicTitle = doc.getString("musicTitle").orEmpty(),
      musicStreamUrl = doc.getString("musicStreamUrl").orEmpty(),
      uploadedByUid = doc.getString("uploadedByUid").orEmpty(),
      createdAtMs = doc.getTimestamp("createdAt")?.toDate()?.time ?: 0L,
      updatedAtMs = doc.getTimestamp("updatedAt")?.toDate()?.time ?: 0L,
      schemaVersion = schemaVersion,
      recipe = decodedRecipe,
    )
  }

  companion object {
    const val COLLECTION_VIDEO_TEMPLATES = "video_templates"
  }
}
