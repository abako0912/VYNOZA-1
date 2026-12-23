package com.vynoza.app.data.templates

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.vynoza.app.BuildConfig
import com.vynoza.app.core.studio.EditorTransitionStyle
import com.vynoza.app.core.templates.MAX_RECIPE_SLOTS
import com.vynoza.app.core.templates.TemplateRecipeCodec
import com.vynoza.app.core.templates.VideoTemplateCategory
import com.vynoza.app.core.templates.VideoTemplateRecord
import com.vynoza.app.core.templates.VideoTemplateStatus
import com.vynoza.app.core.templates.VideoTemplateValidator
import com.vynoza.app.data.preferences.VynozaPreferencesProvider
import com.vynoza.app.push.PushDispatchClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class TemplateUploadSignature(
  val cloudName: String,
  val apiKey: String,
  val timestamp: String,
  val signature: String,
  val folder: String,
  val publicId: String,
  val fullPublicId: String,
  val overwrite: String,
  val allowedFormats: String,
  val resourceType: String,
  val uploadEndpoint: String,
)

data class TemplateUploadedAsset(
  val secureUrl: String,
  val fullPublicId: String,
  val durationMs: Long = 0L,
)

interface AdminTemplateSource {
  suspend fun listTemplates(): Result<List<VideoTemplateRecord>>
  suspend fun requestUploadSignature(templateId: String, assetKind: String): Result<TemplateUploadSignature>
  suspend fun uploadAsset(context: Context, uri: Uri, templateId: String, assetKind: String): Result<TemplateUploadedAsset>
  suspend fun saveTemplate(record: VideoTemplateRecord): Result<VideoTemplateRecord>
  suspend fun deleteTemplate(templateId: String): Result<Unit>
}

class AdminTemplateRepository(
  context: Context,
  private val auth: FirebaseAuth? = null,
  private val workerBaseUrl: String? = BuildConfig.VYNOZA_PUSH_WORKER_URL,
  private val httpClient: OkHttpClient = defaultHttpClient,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AdminTemplateSource {

  private val appContext = context.applicationContext

  override suspend fun listTemplates(): Result<List<VideoTemplateRecord>> =
    withContext(ioDispatcher) {
      runCatching {
        val raw = postAuthorizedJson("/templates/admin/list", JSONObject())
        val json = JSONObject(raw)
        val arr = json.optJSONArray("templates") ?: return@runCatching emptyList()
        buildList {
          for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            add(parseTemplateJson(obj))
          }
        }
      }
    }

  override suspend fun requestUploadSignature(
    templateId: String,
    assetKind: String,
  ): Result<TemplateUploadSignature> =
    withContext(ioDispatcher) {
      runCatching {
        val body = JSONObject().apply {
          put("templateId", templateId)
          put("assetKind", assetKind)
        }
        val raw = postAuthorizedJson("/templates/admin/upload-signature", body)
        val json = JSONObject(raw)
        TemplateUploadSignature(
          cloudName = json.getString("cloudName"),
          apiKey = json.getString("apiKey"),
          timestamp = json.getString("timestamp"),
          signature = json.getString("signature"),
          folder = json.getString("folder"),
          publicId = json.getString("publicId"),
          fullPublicId = json.getString("fullPublicId"),
          overwrite = json.optString("overwrite", "true"),
          allowedFormats = json.optString("allowedFormats", ""),
          resourceType = json.getString("resourceType"),
          uploadEndpoint = json.getString("uploadEndpoint"),
        )
      }
    }

  override suspend fun uploadAsset(
    context: Context,
    uri: Uri,
    templateId: String,
    assetKind: String,
  ): Result<TemplateUploadedAsset> =
    withContext(ioDispatcher) {
      runCatching {
        val sig = requestUploadSignature(templateId, assetKind).getOrThrow()
        val contentResolver = context.contentResolver
        val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
          ?: throw IOException("Could not read selected file.")
        if (bytes.isEmpty()) throw IOException("Selected file is empty.")

        var fileName = if (assetKind == "preview") "preview.mp4" else "cover.jpg"
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
          if (c.moveToFirst()) {
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0) fileName = c.getString(idx)?.takeIf { it.isNotBlank() } ?: fileName
          }
        }
        val mime = contentResolver.getType(uri)
          ?: if (assetKind == "preview") "video/mp4" else "image/jpeg"

        val multipart = MultipartBody.Builder()
          .setType(MultipartBody.FORM)
          .addFormDataPart("file", fileName, bytes.toRequestBody(mime.toMediaType()))
          .addFormDataPart("api_key", sig.apiKey)
          .addFormDataPart("timestamp", sig.timestamp)
          .addFormDataPart("signature", sig.signature)
          .addFormDataPart("folder", sig.folder)
          .addFormDataPart("public_id", sig.publicId)
          .addFormDataPart("overwrite", sig.overwrite)
          .apply {
            if (sig.allowedFormats.isNotBlank()) {
              addFormDataPart("allowed_formats", sig.allowedFormats)
            }
          }
          .build()

        val req = Request.Builder()
          .url(sig.uploadEndpoint)
          .post(multipart)
          .build()

        httpClient.newCall(req).execute().use { res ->
          val resBody = res.body?.string().orEmpty()
          if (!res.isSuccessful) {
            throw IOException("Cloudinary upload failed (${res.code}): ${resBody.take(180)}")
          }
          val json = JSONObject(resBody)
          val secureUrl = json.optString("secure_url")
          if (!secureUrl.startsWith("https://")) {
            throw IOException("Cloudinary returned an invalid asset URL.")
          }
          val durationSec = json.optDouble("duration", 0.0)
          TemplateUploadedAsset(
            secureUrl = secureUrl,
            fullPublicId = json.optString("public_id", sig.fullPublicId),
            durationMs = if (durationSec > 0.0) (durationSec * 1000.0).toLong() else 0L,
          )
        }
      }
    }

  override suspend fun saveTemplate(record: VideoTemplateRecord): Result<VideoTemplateRecord> =
    withContext(ioDispatcher) {
      runCatching {
        val body = JSONObject().apply {
          put("templateId", record.templateId)
          put("name", record.name.trim())
          put("description", record.description.trim())
          put("category", record.category.wireValue)
          put("status", record.status.wireValue)
          put("featured", record.featured)
          put("previewVideoUrl", record.previewVideoUrl.trim())
          put("previewVideoPublicId", record.previewVideoPublicId.trim())
          put("coverImageUrl", record.coverImageUrl.trim())
          put("coverImagePublicId", record.coverImagePublicId.trim())
          put("durationMs", record.durationMs.coerceIn(1_000L, 120_000L))
          put("requiredPhotoCount", record.requiredPhotoCount.coerceIn(0, MAX_RECIPE_SLOTS))
          put("requiredVideoCount", record.requiredVideoCount.coerceIn(0, MAX_RECIPE_SLOTS))
          put("slotsJson", record.slotsJson)
          put("effectPresetId", record.effectPresetId)
          put("transitionStyle", record.transitionStyle.wireValue)
          put("textPlaceholder", record.textPlaceholder.trim())
          put("musicTrackId", record.musicTrackId.trim())
          put("musicTitle", record.musicTitle.trim())
          put("musicStreamUrl", record.musicStreamUrl.trim())
          val encodedRecipe = record.recipeJson
          put("schemaVersion", if (encodedRecipe.isNotBlank()) 2 else record.schemaVersion.coerceIn(1, 2))
          put("recipeJson", encodedRecipe)
        }
        val raw = postAuthorizedJson("/templates/admin/save", body)
        val json = JSONObject(raw)
        val savedObj = json.getJSONObject("template")
        parseTemplateJson(savedObj)
      }
    }

  override suspend fun deleteTemplate(templateId: String): Result<Unit> =
    withContext(ioDispatcher) {
      runCatching {
        postAuthorizedJson(
          "/templates/admin/delete",
          JSONObject().apply { put("templateId", templateId) },
        )
        Unit
      }
    }

  private suspend fun postAuthorizedJson(path: String, payload: JSONObject): String {
    val cleanBase = PushDispatchClient.resolveConfiguredWorkerUrl(workerBaseUrl)?.removeSuffix("/notify")?.trimEnd('/')
      ?: throw IOException("VYNOZA Worker URL is not configured.")
    val user = (auth ?: runCatching { Firebase.auth }.getOrNull())?.currentUser
      ?: throw IOException("Sign in as the VYNOZA owner to manage templates.")
    val idToken = user.getIdToken(false).await()?.token?.trim().orEmpty()
    if (idToken.isBlank()) throw IOException("Unable to verify Firebase session token.")
    val installationId =
      runCatching { VynozaPreferencesProvider.get(appContext).getOrCreateInstallationId() }.getOrDefault("")

    val req = Request.Builder()
      .url("$cleanBase$path")
      .header("Authorization", "Bearer $idToken")
      .apply {
        if (installationId.isNotBlank()) header("X-Vynoza-Installation-Id", installationId)
      }
      .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
      .build()

    httpClient.newCall(req).execute().use { res ->
      val body = res.body?.string().orEmpty()
      if (!res.isSuccessful) {
        val message =
          runCatching { JSONObject(body).optString("error") }.getOrNull().orEmpty()
            .ifBlank { "Request failed (HTTP ${res.code})." }
        throw IOException(message)
      }
      return body
    }
  }

  private fun parseTemplateJson(obj: JSONObject): VideoTemplateRecord {
    val slotsJson = obj.optString("slotsJson", "[]")
    val recipeJson = obj.optString("recipeJson", "")
    val decodedRecipe = TemplateRecipeCodec.decode(recipeJson)
    val schemaVersion = obj.optInt("schemaVersion", if (decodedRecipe != null) 2 else 1).coerceIn(1, 2)
    return VideoTemplateRecord(
      templateId = obj.optString("templateId", ""),
      name = obj.optString("name", ""),
      description = obj.optString("description", ""),
      category = VideoTemplateCategory.fromWire(obj.optString("category", "for_you")),
      status = VideoTemplateStatus.fromWire(obj.optString("status", "draft")),
      featured = obj.optBoolean("featured", false),
      previewVideoUrl = obj.optString("previewVideoUrl", ""),
      previewVideoPublicId = obj.optString("previewVideoPublicId", ""),
      coverImageUrl = obj.optString("coverImageUrl", ""),
      coverImagePublicId = obj.optString("coverImagePublicId", ""),
      durationMs = obj.optLong("durationMs", 5_000L).coerceAtLeast(1_000L),
      requiredPhotoCount = obj.optInt("requiredPhotoCount", 0).coerceIn(0, MAX_RECIPE_SLOTS),
      requiredVideoCount = obj.optInt("requiredVideoCount", 0).coerceIn(0, MAX_RECIPE_SLOTS),
      slots = VideoTemplateValidator.decodeSlots(slotsJson),
      effectPresetId = obj.optString("effectPresetId", "none"),
      transitionStyle = EditorTransitionStyle.fromWire(obj.optString("transitionStyle", "none")),
      textPlaceholder = obj.optString("textPlaceholder", ""),
      musicTrackId = obj.optString("musicTrackId", ""),
      musicTitle = obj.optString("musicTitle", ""),
      musicStreamUrl = obj.optString("musicStreamUrl", ""),
      uploadedByUid = obj.optString("uploadedByUid", ""),
      createdAtMs = obj.optLong("createdAtMs", 0L),
      updatedAtMs = obj.optLong("updatedAtMs", 0L),
      schemaVersion = schemaVersion,
      recipe = decodedRecipe,
    )
  }

  companion object {
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val defaultHttpClient: OkHttpClient by lazy {
      OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .build()
    }
  }
}
