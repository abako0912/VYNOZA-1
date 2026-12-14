package com.vynoza.app.data.music

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.vynoza.app.BuildConfig
import com.vynoza.app.data.preferences.VynozaPreferencesProvider
import com.vynoza.app.data.service.CloudinaryMediaStorageService
import com.vynoza.app.data.service.MediaStorageService
import com.vynoza.app.data.service.VideoUploadResult
import com.vynoza.app.push.PushDispatchClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class MusicAdminStatus(
  val isOwner: Boolean,
  val uid: String = "",
  val ownerConfigured: Boolean = false,
  val cloudinaryConfigured: Boolean = false,
)

data class PickedAudioMetadata(
  val uriString: String,
  val displayName: String,
  val fileSizeBytes: Long,
  val mimeType: String,
  val durationSeconds: Int,
  val title: String,
  val artistName: String,
  val genre: String,
  val sha256: String,
)

data class LibraryTrackSaveInput(
  val trackId: String,
  val title: String,
  val artistName: String,
  val genre: String,
  val mood: String = "",
  val durationSeconds: Int,
  val fileSizeBytes: Long,
  val mimeType: String,
  val sha256: String,
  val streamUrl: String,
  val cloudinaryPublicId: String,
  val artworkUrl: String? = null,
  val published: Boolean = true,
)

interface AdminMusicSource {
  suspend fun checkAdminStatus(): Result<MusicAdminStatus>

  suspend fun inspectPickedAudio(
    context: Context,
    uri: Uri,
  ): Result<PickedAudioMetadata>

  suspend fun listAllTracks(): Result<List<VynozaLibraryTrack>>

  suspend fun uploadAudioFile(
    context: Context,
    uri: Uri,
    publicId: String,
    mimeType: String,
    fileName: String,
    sizeBytes: Long,
    onProgress: (Float?) -> Unit,
  ): VideoUploadResult

  suspend fun saveTrackMetadata(input: LibraryTrackSaveInput): Result<VynozaLibraryTrack>

  suspend fun deleteTrack(
    trackId: String,
    cloudinaryPublicId: String,
  ): Result<Unit>
}

class WorkerAdminMusicRepository(
  context: Context,
  private val mediaStorageService: MediaStorageService = CloudinaryMediaStorageService(),
  private val vynozaMusicSource: VynozaMusicSource? = null,
  private val auth: FirebaseAuth = Firebase.auth,
  private val workerBaseUrl: String = BuildConfig.VYNOZA_PUSH_WORKER_URL,
  private val httpClient: OkHttpClient =
    OkHttpClient.Builder()
      .connectTimeout(15, TimeUnit.SECONDS)
      .readTimeout(30, TimeUnit.SECONDS)
      .writeTimeout(30, TimeUnit.SECONDS)
      .build(),
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AdminMusicSource {

  private val appContext = context.applicationContext

  private suspend fun resolveWorkerAuth(
    forceRefreshToken: Boolean = false,
  ): Result<Pair<String, Pair<String, String>>> {
    val cleanBase = PushDispatchClient.resolveConfiguredWorkerUrl(workerBaseUrl)?.removeSuffix("/notify")
    if (cleanBase == null) {
      safeDiagWarn("resolveWorkerAuth: Worker URL not configured")
      return Result.failure(IllegalStateException("VYNOZA Worker URL is not configured."))
    }
    val user = auth.currentUser
    if (user == null) {
      safeDiagWarn("resolveWorkerAuth: no signed-in Firebase user")
      return Result.failure(IllegalStateException("Sign in again to manage the music library."))
    }
    val idToken =
      runCatching { user.getIdToken(forceRefreshToken).await()?.token?.trim().orEmpty() }.getOrDefault("")
    if (idToken.isBlank()) {
      safeDiagWarn("resolveWorkerAuth: blank Firebase ID token (forceRefresh=$forceRefreshToken)")
      return Result.failure(IllegalStateException("Unable to verify Firebase session token."))
    }
    val installationId =
      runCatching { VynozaPreferencesProvider.get(appContext).getOrCreateInstallationId() }.getOrDefault("")
    if (installationId.isBlank()) {
      safeDiagWarn("resolveWorkerAuth: blank installationId")
    }
    return Result.success(cleanBase to (idToken to installationId))
  }

  private suspend fun executeAuthorizedPost(
    path: String,
    bodyJson: JSONObject,
  ): String {
    val (baseUrl, authPair) = resolveWorkerAuth(forceRefreshToken = false).getOrThrow()
    val (idToken, installationId) = authPair
    return try {
      postJson(baseUrl, path, bodyJson, idToken, installationId)
    } catch (err: WorkerHttpException) {
      if (err.statusCode == 401 || err.errorCode == "stale_token_auth_time") {
        safeDiagWarn("POST $path status=${err.statusCode} code=${err.errorCode ?: "none"} -> retrying with forced token refresh")
        val (retryBase, retryAuth) = resolveWorkerAuth(forceRefreshToken = true).getOrThrow()
        postJson(retryBase, path, bodyJson, retryAuth.first, retryAuth.second)
      } else {
        throw err
      }
    }
  }

  override suspend fun checkAdminStatus(): Result<MusicAdminStatus> =
    withContext(ioDispatcher) {
      runCatching {
        val raw = executeAuthorizedPost("/music/admin/status", JSONObject())
        val json = JSONObject(raw)
        val status =
          MusicAdminStatus(
            isOwner = json.optBoolean("isOwner", false),
            uid = json.optString("uid", ""),
            ownerConfigured = json.optBoolean("ownerConfigured", false),
            cloudinaryConfigured = json.optBoolean("cloudinaryConfigured", false),
          )
        safeDiagDebug(
          "POST /music/admin/status -> HTTP 200 isOwner=${status.isOwner} ownerConfigured=${status.ownerConfigured} cloudinaryConfigured=${status.cloudinaryConfigured}"
        )
        status
      }.onFailure { err ->
        val details =
          if (err is WorkerHttpException) {
            "HTTP ${err.statusCode} code=${err.errorCode ?: "none"}"
          } else {
            err.javaClass.simpleName
          }
        safeDiagWarn("checkAdminStatus failed: $details")
      }
    }

  override suspend fun inspectPickedAudio(
    context: Context,
    uri: Uri,
  ): Result<PickedAudioMetadata> =
    withContext(ioDispatcher) {
      runCatching {
        val resolver = context.contentResolver
        var displayName = "vynoza_track.mp3"
        var reportedSize: Long? = null
        resolver.query(uri, null, null, null, null)?.use { cursor ->
          val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
          val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
          if (cursor.moveToFirst()) {
            if (nameIdx >= 0) {
              cursor.getString(nameIdx)?.trim()?.takeIf { it.isNotEmpty() }?.let { displayName = it }
            }
            if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
              reportedSize = cursor.getLong(sizeIdx).takeIf { it > 0L }
            }
          }
        }

        val mimeType = resolveAudioMimeType(resolver.getType(uri), displayName, uri)
          ?: throw IllegalArgumentException("Unsupported audio format for \"$displayName\".")

        val digest = MessageDigest.getInstance("SHA-256")
        var byteCount = 0L
        val buffer = ByteArray(16 * 1024)
        val stream = resolver.openInputStream(uri)
          ?: throw IOException("Unable to open \"$displayName\".")
        stream.use { input ->
          while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            byteCount += read
            if (byteCount > MAX_AUDIO_FILE_BYTES) {
              throw IllegalArgumentException("\"$displayName\" exceeds the 100 MB file limit.")
            }
            digest.update(buffer, 0, read)
          }
        }
        val finalSize = byteCount.takeIf { it > 0L } ?: reportedSize ?: 0L
        if (finalSize <= 0L) {
          throw IllegalArgumentException("\"$displayName\" appears to be empty.")
        }
        val sha256 = digest.digest().joinToString("") { "%02x".format(it) }

        val retriever = MediaMetadataRetriever()
        var embeddedTitle: String? = null
        var embeddedArtist: String? = null
        var embeddedGenre: String? = null
        var durationSeconds = 0
        try {
          retriever.setDataSource(context, uri)
          embeddedTitle = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim()
          embeddedArtist =
            (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
              ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST))?.trim()
          embeddedGenre = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE)?.trim()
          val durMs =
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
          durationSeconds = ((durMs + 500L) / 1000L).toInt()
        } catch (_: Exception) {
          // Some providers expose streams where ID3 metadata fails while container playback works.
        } finally {
          runCatching { retriever.release() }
        }

        if (durationSeconds !in 1..MAX_AUDIO_DURATION_SECONDS) {
          if (durationSeconds > MAX_AUDIO_DURATION_SECONDS) {
            throw IllegalArgumentException("\"$displayName\" exceeds the 30-minute track duration limit.")
          }
          throw IllegalArgumentException("Could not read a valid audio duration from \"$displayName\".")
        }

        val fallbackTitle =
          displayName.substringBeforeLast('.')
            .replace('_', ' ')
            .replace('-', ' ')
            .trim()
            .ifBlank { "Untitled Track" }
            .take(120)

        PickedAudioMetadata(
          uriString = uri.toString(),
          displayName = displayName,
          fileSizeBytes = finalSize,
          mimeType = mimeType,
          durationSeconds = durationSeconds,
          title = embeddedTitle?.takeIf { it.isNotBlank() }?.take(120) ?: fallbackTitle,
          artistName = embeddedArtist?.takeIf { it.isNotBlank() }?.take(100) ?: "VYNOZA Sound",
          genre = normalizeGenre(embeddedGenre),
          sha256 = sha256,
        )
      }
    }

  override suspend fun listAllTracks(): Result<List<VynozaLibraryTrack>> =
    withContext(ioDispatcher) {
      runCatching {
        val raw = executeAuthorizedPost("/music/admin/tracks/list", JSONObject())
        val arr = JSONObject(raw).optJSONArray("tracks") ?: JSONArray()
        buildList {
          for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            parseWorkerTrackJson(item)?.let(::add)
          }
        }
      }
    }

  override suspend fun uploadAudioFile(
    context: Context,
    uri: Uri,
    publicId: String,
    mimeType: String,
    fileName: String,
    sizeBytes: Long,
    onProgress: (Float?) -> Unit,
  ): VideoUploadResult {
    val (baseUrl, authPair) =
      resolveWorkerAuth().getOrElse { err ->
        return VideoUploadResult.Error(err.message ?: "Authentication required for upload.")
      }
    val (idToken, installationId) = authPair
    return mediaStorageService.uploadSignedLibraryAudio(
      context = context,
      uri = uri,
      publicId = publicId,
      mimeType = mimeType,
      fileName = fileName,
      knownSizeBytes = sizeBytes,
      workerBaseUrl = baseUrl,
      firebaseIdToken = idToken,
      installationId = installationId,
      onProgress = onProgress,
    )
  }

  override suspend fun saveTrackMetadata(input: LibraryTrackSaveInput): Result<VynozaLibraryTrack> =
    withContext(ioDispatcher) {
      runCatching {
        val payload =
          JSONObject().apply {
            put("trackId", input.trackId)
            put("title", input.title.trim())
            put("artistName", input.artistName.trim())
            put("genre", input.genre.trim().ifBlank { "Electronic" })
            put("mood", input.mood.trim())
            put("durationSeconds", input.durationSeconds)
            put("fileSizeBytes", input.fileSizeBytes)
            put("mimeType", input.mimeType)
            put("sha256", input.sha256)
            put("streamUrl", input.streamUrl)
            put("cloudinaryPublicId", input.cloudinaryPublicId)
            input.artworkUrl?.takeIf { it.isNotBlank() }?.let { put("artworkUrl", it) }
            put("published", input.published)
          }
        val raw = executeAuthorizedPost("/music/admin/tracks/save", payload)
        val trackJson = JSONObject(raw).optJSONObject("track")
          ?: throw IOException("Worker returned no track record.")
        val saved = parseWorkerTrackJson(trackJson)
          ?: throw IOException("Worker returned malformed track record.")
        vynozaMusicSource?.invalidateCache()
        saved
      }
    }

  override suspend fun deleteTrack(
    trackId: String,
    cloudinaryPublicId: String,
  ): Result<Unit> =
    withContext(ioDispatcher) {
      runCatching {
        val payload =
          JSONObject().apply {
            put("trackId", trackId)
            if (cloudinaryPublicId.isNotBlank()) {
              put("publicId", cloudinaryPublicId)
            }
          }
        executeAuthorizedPost("/music/admin/delete", payload)
        vynozaMusicSource?.invalidateCache()
        Unit
      }
    }

  private fun postJson(
    baseUrl: String,
    path: String,
    bodyJson: JSONObject,
    firebaseIdToken: String,
    installationId: String,
  ): String {
    val requestBuilder =
      Request.Builder()
        .url("$baseUrl$path")
        .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        .header("Authorization", "Bearer $firebaseIdToken")
        .header("Accept", "application/json")
    if (installationId.isNotBlank()) {
      requestBuilder.header("X-Vynoza-Installation-Id", installationId)
    }
    val targetHost = runCatching { java.net.URI(baseUrl).host }.getOrNull() ?: "worker"
    httpClient.newCall(requestBuilder.build()).execute().use { response ->
      val bodyText = response.body?.string().orEmpty()
      if (!response.isSuccessful) {
        val parsed = runCatching { JSONObject(bodyText) }.getOrNull()
        val errCode = parsed?.optString("code", "")?.takeIf { it.isNotBlank() }
        safeDiagWarn(
          "POST $path ($targetHost) failed: HTTP ${response.code} code=${errCode ?: "none"} hasInstallationHeader=${installationId.isNotBlank()}"
        )
        val errMsg =
          parsed?.optString("error", "")?.takeIf { it.isNotBlank() }
            ?: "Admin music request failed (HTTP ${response.code})."
        throw WorkerHttpException(response.code, errCode, errMsg)
      }
      return bodyText
    }
  }

  private class WorkerHttpException(
    val statusCode: Int,
    val errorCode: String?,
    message: String,
  ) : IOException(message)

  private fun resolveAudioMimeType(providerType: String?, fileName: String, uri: Uri): String? {
    val cleanProvider = providerType?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanProvider != null &&
      !cleanProvider.equals("application/octet-stream", ignoreCase = true) &&
      !cleanProvider.equals("audio/*", ignoreCase = true)
    ) {
      if (cleanProvider.startsWith("audio/", ignoreCase = true) || cleanProvider.equals("application/ogg", ignoreCase = true)) {
        return cleanProvider.lowercase()
      }
      return null
    }
    val ext =
      fileName.substringAfterLast('.', "").lowercase().takeIf { it.isNotBlank() }
        ?: MimeTypeMap.getFileExtensionFromUrl(uri.toString()).lowercase().takeIf { it.isNotBlank() }
        ?: return "audio/mpeg"
    return when (ext) {
      "mp3" -> "audio/mpeg"
      "m4a", "mp4" -> "audio/mp4"
      "aac" -> "audio/aac"
      "ogg", "opus" -> "audio/ogg"
      "wav" -> "audio/wav"
      "flac" -> "audio/flac"
      else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        ?.takeIf { it.startsWith("audio/", ignoreCase = true) }
    }
  }

  private fun normalizeGenre(raw: String?): String {
    val clean = raw?.trim().orEmpty()
    if (clean.isEmpty()) return "Electronic"
    val match =
      AudiusDiscoveryCategory.entries.firstOrNull { cat ->
        cat.apiGenre != null && (
          cat.apiGenre.equals(clean, ignoreCase = true) ||
            cat.label.equals(clean, ignoreCase = true)
          )
      }
    return match?.apiGenre ?: clean.take(40)
  }

  companion object {
    private const val DIAG_TAG = "VynozaAdminDiag"
    private const val MAX_AUDIO_FILE_BYTES = 100L * 1024L * 1024L
    private const val MAX_AUDIO_DURATION_SECONDS = 1800

    private fun safeDiagDebug(message: String) {
      runCatching { Log.d(DIAG_TAG, message) }
    }

    private fun safeDiagWarn(message: String) {
      runCatching { Log.w(DIAG_TAG, message) }
    }

    internal fun parseWorkerTrackJson(obj: JSONObject): VynozaLibraryTrack? {
      val id = obj.optString("trackId").trim()
      val title = obj.optString("title").trim()
      val streamUrl = obj.optString("streamUrl").trim()
      if (id.isEmpty() || title.isEmpty() || streamUrl.isEmpty()) return null
      return VynozaLibraryTrack(
        id = id,
        title = title,
        artistName = obj.optString("artistName").trim().ifBlank { "VYNOZA Sound" },
        genre = obj.optString("genre").trim().ifBlank { "Electronic" },
        mood = obj.optString("mood").trim(),
        durationSeconds = obj.optInt("durationSeconds", 30).coerceAtLeast(1),
        fileSizeBytes = obj.optLong("fileSizeBytes", 0L).coerceAtLeast(0L),
        mimeType = obj.optString("mimeType").trim().ifBlank { "audio/mpeg" },
        sha256 = obj.optString("sha256").trim(),
        streamUrl = streamUrl,
        cloudinaryPublicId = obj.optString("cloudinaryPublicId").trim(),
        artworkUrl = obj.optString("artworkUrl").trim().takeIf { it.isNotBlank() && !it.equals("null", true) },
        published = obj.optBoolean("published", false),
        playCount = obj.optLong("playCount", 0L).coerceAtLeast(0L),
        uploadedByUid = obj.optString("uploadedByUid").trim(),
        createdAtMs = obj.optLong("createdAtMs", 0L),
        updatedAtMs = obj.optLong("updatedAtMs", 0L),
      )
    }
  }
}
