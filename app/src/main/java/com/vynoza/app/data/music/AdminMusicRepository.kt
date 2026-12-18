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

enum class AdminVerificationFailureReason {
  NETWORK_ERROR,
  SERVER_ERROR,
  AUTH_REQUIRED,
  SESSION_NOT_REGISTERED,
  FORBIDDEN,
}

class AdminVerificationException(
  val reason: AdminVerificationFailureReason,
  val httpStatus: Int? = null,
  val errorCode: String? = null,
  val stage: String? = null,
  message: String,
  cause: Throwable? = null,
) : IOException(message, cause)

data class MusicAdminStatus(
  val isOwner: Boolean,
  val uid: String = "",
  val ownerConfigured: Boolean = false,
  val cloudinaryConfigured: Boolean = false,
)

data class AdminSetupStatus(
  val setupAvailable: Boolean,
  val setupCompleted: Boolean,
  val ownerConfigured: Boolean,
  val setupConfigured: Boolean = setupAvailable || setupCompleted,
)

data class AdminSetupLoginSession(
  val setupToken: String,
  val expiresInSec: Int = 600,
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
  suspend fun checkAdminSetupStatus(): Result<AdminSetupStatus> =
    Result.success(
      AdminSetupStatus(
        setupAvailable = false,
        setupCompleted = true,
        ownerConfigured = true,
        setupConfigured = true,
      )
    )

  suspend fun loginWithAdminSetup(
    username: String,
    password: String,
  ): Result<AdminSetupLoginSession> =
    Result.failure(
      AdminVerificationException(
        reason = AdminVerificationFailureReason.FORBIDDEN,
        httpStatus = 403,
        errorCode = "admin_setup_completed",
        message = "Initial Admin setup is permanently disabled.",
      )
    )

  suspend fun completeAdminSetup(
    setupToken: String,
    email: String,
    password: String,
    confirmPassword: String,
  ): Result<Unit> =
    Result.failure(
      AdminVerificationException(
        reason = AdminVerificationFailureReason.FORBIDDEN,
        httpStatus = 403,
        errorCode = "admin_setup_completed",
        message = "Initial Admin setup is permanently disabled.",
      )
    )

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
  private val auth: FirebaseAuth? = null,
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
      return Result.failure(
        AdminVerificationException(
          reason = AdminVerificationFailureReason.SERVER_ERROR,
          errorCode = "worker_url_missing",
          message = "VYNOZA Worker URL is not configured.",
        )
      )
    }
    val resolvedAuth = auth ?: runCatching { Firebase.auth }.getOrNull()
    val user = resolvedAuth?.currentUser
    if (user == null) {
      safeDiagWarn("resolveWorkerAuth: no signed-in Firebase user")
      return Result.failure(
        AdminVerificationException(
          reason = AdminVerificationFailureReason.AUTH_REQUIRED,
          errorCode = "no_signed_in_user",
          message = "Sign in again to manage the music library.",
        )
      )
    }
    val idToken =
      runCatching { user.getIdToken(forceRefreshToken).await()?.token?.trim().orEmpty() }.getOrDefault("")
    if (idToken.isBlank()) {
      safeDiagWarn("resolveWorkerAuth: blank Firebase ID token (forceRefresh=$forceRefreshToken)")
      return Result.failure(
        AdminVerificationException(
          reason = AdminVerificationFailureReason.AUTH_REQUIRED,
          errorCode = "blank_firebase_token",
          message = "Unable to verify Firebase session token.",
        )
      )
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
    } catch (err: AdminVerificationException) {
      if (err.httpStatus == 401 || err.errorCode == "stale_token_auth_time") {
        safeDiagWarn("POST $path status=${err.httpStatus} code=${err.errorCode ?: "none"} -> retrying with forced token refresh")
        val (retryBase, retryAuth) = resolveWorkerAuth(forceRefreshToken = true).getOrThrow()
        postJson(retryBase, path, bodyJson, retryAuth.first, retryAuth.second)
      } else {
        throw err
      }
    }
  }

  private fun resolveBaseWorkerUrl(): String {
    val cleanBase = PushDispatchClient.resolveConfiguredWorkerUrl(workerBaseUrl)?.removeSuffix("/notify")
    if (cleanBase != null) return cleanBase
    safeDiagWarn("resolveBaseWorkerUrl: Worker URL not configured")
    throw AdminVerificationException(
      reason = AdminVerificationFailureReason.SERVER_ERROR,
      errorCode = "worker_url_missing",
      message = "VYNOZA Worker URL is not configured.",
    )
  }

  override suspend fun checkAdminSetupStatus(): Result<AdminSetupStatus> =
    withContext(ioDispatcher) {
      runCatching {
        val baseUrl = resolveBaseWorkerUrl()
        val raw = postUnauthenticatedJson(baseUrl, "/music/admin/setup/status", JSONObject())
        val json = parseJsonResponse(raw)
        AdminSetupStatus(
          setupAvailable = json.optBoolean("setupAvailable", false),
          setupCompleted = json.optBoolean("setupCompleted", false),
          ownerConfigured = json.optBoolean("ownerConfigured", false),
          setupConfigured = json.optBoolean("setupConfigured", false),
        )
      }.fold(
        onSuccess = { Result.success(it) },
        onFailure = { err -> Result.failure(toTypedException(err, "checkAdminSetupStatus")) },
      )
    }

  override suspend fun loginWithAdminSetup(
    username: String,
    password: String,
  ): Result<AdminSetupLoginSession> =
    withContext(ioDispatcher) {
      runCatching {
        val baseUrl = resolveBaseWorkerUrl()
        val payload =
          JSONObject().apply {
            put("username", username.trim())
            put("password", password)
          }
        val raw = postUnauthenticatedJson(baseUrl, "/music/admin/setup/login", payload)
        val json = parseJsonResponse(raw)
        val setupToken = json.optString("setupToken", "").trim()
        if (setupToken.isBlank()) {
          throw AdminVerificationException(
            reason = AdminVerificationFailureReason.SERVER_ERROR,
            errorCode = "missing_setup_token",
            message = "Admin setup server did not return an authorization token.",
          )
        }
        AdminSetupLoginSession(
          setupToken = setupToken,
          expiresInSec = json.optInt("expiresInSec", 600).coerceAtLeast(60),
        )
      }.fold(
        onSuccess = { Result.success(it) },
        onFailure = { err -> Result.failure(toTypedException(err, "loginWithAdminSetup")) },
      )
    }

  override suspend fun completeAdminSetup(
    setupToken: String,
    email: String,
    password: String,
    confirmPassword: String,
  ): Result<Unit> =
    withContext(ioDispatcher) {
      runCatching {
        val baseUrl = resolveBaseWorkerUrl()
        val payload =
          JSONObject().apply {
            put("setupToken", setupToken)
            put("email", email.trim())
            put("password", password)
            put("confirmPassword", confirmPassword)
          }
        val raw = postUnauthenticatedJson(baseUrl, "/music/admin/setup/complete", payload)
        val json = parseJsonResponse(raw)
        if (!json.optBoolean("setupCompleted", false)) {
          throw AdminVerificationException(
            reason = AdminVerificationFailureReason.SERVER_ERROR,
            errorCode = "setup_not_completed",
            message = "Permanent Admin account creation did not complete.",
          )
        }
        Unit
      }.fold(
        onSuccess = { Result.success(it) },
        onFailure = { err -> Result.failure(toTypedException(err, "completeAdminSetup")) },
      )
    }

  override suspend fun checkAdminStatus(): Result<MusicAdminStatus> =
    withContext(ioDispatcher) {
      runCatching {
        val raw = executeAuthorizedPost("/music/admin/status", JSONObject())
        val json = parseJsonResponse(raw)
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
      }.fold(
        onSuccess = { Result.success(it) },
        onFailure = { err -> Result.failure(toTypedException(err, "checkAdminStatus")) },
      )
    }

  private fun parseJsonResponse(raw: String): JSONObject =
    try {
      JSONObject(raw)
    } catch (err: Exception) {
      throw AdminVerificationException(
        reason = AdminVerificationFailureReason.SERVER_ERROR,
        errorCode = "malformed_worker_response",
        message = "Invalid response from VYNOZA Worker.",
        cause = err,
      )
    }

  private fun toTypedException(
    err: Throwable,
    operation: String,
  ): AdminVerificationException {
    val typed =
      when (err) {
        is AdminVerificationException -> err
        is IOException ->
          AdminVerificationException(
            reason = AdminVerificationFailureReason.NETWORK_ERROR,
            message = err.message ?: "Network error contacting VYNOZA Worker.",
            cause = err,
          )
        else ->
          AdminVerificationException(
            reason = AdminVerificationFailureReason.SERVER_ERROR,
            message = err.message ?: "Unable to verify admin request.",
            cause = err,
          )
      }
    val details =
      if (typed.httpStatus != null) {
        "reason=${typed.reason} HTTP ${typed.httpStatus} code=${typed.errorCode ?: "none"} stage=${typed.stage ?: "none"}"
      } else {
        "reason=${typed.reason} type=${err.javaClass.simpleName}"
      }
    safeDiagWarn("$operation failed: $details")
    return typed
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

  private fun postUnauthenticatedJson(
    baseUrl: String,
    path: String,
    bodyJson: JSONObject,
  ): String =
    executeJsonPost(
      baseUrl = baseUrl,
      path = path,
      bodyJson = bodyJson,
      firebaseIdToken = null,
      installationId = null,
    )

  private fun postJson(
    baseUrl: String,
    path: String,
    bodyJson: JSONObject,
    firebaseIdToken: String,
    installationId: String,
  ): String =
    executeJsonPost(
      baseUrl = baseUrl,
      path = path,
      bodyJson = bodyJson,
      firebaseIdToken = firebaseIdToken,
      installationId = installationId,
    )

  private fun executeJsonPost(
    baseUrl: String,
    path: String,
    bodyJson: JSONObject,
    firebaseIdToken: String?,
    installationId: String?,
  ): String {
    val requestBuilder =
      Request.Builder()
        .url("$baseUrl$path")
        .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        .header("Accept", "application/json")
    if (!firebaseIdToken.isNullOrBlank()) {
      requestBuilder.header("Authorization", "Bearer $firebaseIdToken")
    }
    if (!installationId.isNullOrBlank()) {
      requestBuilder.header("X-Vynoza-Installation-Id", installationId)
    }
    val targetHost = runCatching { java.net.URI(baseUrl).host }.getOrNull() ?: "worker"
    httpClient.newCall(requestBuilder.build()).execute().use { response ->
      val bodyText = response.body?.string().orEmpty()
      if (!response.isSuccessful) {
        val parsed = runCatching { JSONObject(bodyText) }.getOrNull()
        val errCode = parsed?.optString("code", "")?.takeIf { it.isNotBlank() }
        val errStage = parsed?.optString("stage", "")?.takeIf { it.isNotBlank() }
        safeDiagWarn(
          "POST $path ($targetHost) failed: HTTP ${response.code} code=${errCode ?: "none"} stage=${errStage ?: "none"} hasInstallationHeader=${!installationId.isNullOrBlank()}"
        )
        val errMsg =
          parsed?.optString("error", "")?.takeIf { it.isNotBlank() }
            ?: "Admin request failed (HTTP ${response.code})."
        throw AdminVerificationException(
          reason = classifyHttpFailure(response.code, errCode),
          httpStatus = response.code,
          errorCode = errCode,
          stage = errStage,
          message = errMsg,
        )
      }
      return bodyText
    }
  }

  private fun classifyHttpFailure(
    statusCode: Int,
    errorCode: String?,
  ): AdminVerificationFailureReason =
    when {
      statusCode == 401 -> AdminVerificationFailureReason.AUTH_REQUIRED
      statusCode == 403 && errorCode in SESSION_FAILURE_CODES ->
        AdminVerificationFailureReason.SESSION_NOT_REGISTERED
      statusCode == 403 -> AdminVerificationFailureReason.FORBIDDEN
      statusCode >= 500 || statusCode == 408 || statusCode == 429 ->
        AdminVerificationFailureReason.SERVER_ERROR
      else -> AdminVerificationFailureReason.SERVER_ERROR
    }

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
    private val SESSION_FAILURE_CODES =
      setOf(
        "session_not_found",
        "session_expired",
        "session_revoked",
        "session_reauth_required",
        "session_owner_mismatch",
        "stale_token_auth_time",
      )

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
