package com.vynoza.app.data.service

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.vynoza.app.push.PushDispatchClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

data class LocalVideoClip(
  val uri: Uri,
  val displayName: String,
  val sizeBytes: Long?,
  val mimeType: String?,
  val source: ClipSource,
)

enum class ClipSource {
  GALLERY_PICKER,
  CAMERA_CAPTURE,
  TEMPLATE_STUDIO,
}

sealed interface ClipValidationResult {
  data class Valid(val resolvedMimeType: String, val sizeBytes: Long?) : ClipValidationResult
  data class Invalid(val reason: String) : ClipValidationResult
}

sealed interface VideoUploadResult {
  data class Success(
    val secureUrl: String,
    val publicId: String,
    val deliveryType: String = "upload",
  ) : VideoUploadResult
  data class Error(val message: String) : VideoUploadResult
}

data class ProtectedPlaybackMedia(
  val playbackUrl: String,
  val thumbnailUrl: String? = null,
  val deliveryType: String = "upload",
  val downloadAllowed: Boolean = true,
)

sealed interface ImageUploadResult {
  data class Success(val secureUrl: String, val publicId: String) : ImageUploadResult
  data class Error(val message: String) : ImageUploadResult
}

interface MediaStorageService {
  fun inspectLocalClip(context: Context, uri: Uri, source: ClipSource): LocalVideoClip
  fun validateClipForUpload(context: Context, clip: LocalVideoClip): ClipValidationResult
  suspend fun uploadVideo(
    context: Context,
    clip: LocalVideoClip,
    onProgress: (Float?) -> Unit,
  ): VideoUploadResult

  suspend fun uploadVideo(
    context: Context,
    clip: LocalVideoClip,
    visibility: String,
    workerBaseUrl: String,
    firebaseIdToken: String?,
    installationId: String?,
    onProgress: (Float?) -> Unit,
  ): VideoUploadResult {
    val cleanVisibility = visibility.trim().lowercase()
    return if (cleanVisibility == "public") {
      uploadVideo(context, clip, onProgress)
    } else {
      VideoUploadResult.Error(
        "Protected video upload requires an authenticated media storage implementation."
      )
    }
  }

  suspend fun resolveProtectedPlaybackMedia(
    workerBaseUrl: String,
    firebaseIdToken: String,
    videoId: String,
    installationId: String? = null,
    purpose: String = "playback",
  ): Result<ProtectedPlaybackMedia> =
    Result.failure(IllegalStateException("Protected playback resolution unavailable."))

  suspend fun uploadProfileImage(
    context: Context,
    uri: Uri,
    onProgress: (Float?) -> Unit = {},
  ): ImageUploadResult = ImageUploadResult.Error("Profile image upload is not available.")

  suspend fun uploadEventImage(
    context: Context,
    uri: Uri,
    eventId: String,
    assetKind: String,
    onProgress: (Float?) -> Unit = {},
  ): ImageUploadResult = ImageUploadResult.Error("Event image upload is not available.")

  suspend fun deleteRemoteVideoMedia(
    workerBaseUrl: String,
    firebaseIdToken: String,
    videoId: String,
    publicId: String,
    installationId: String? = null,
  ): Result<Boolean> = Result.success(false)

  suspend fun uploadSignedLibraryAudio(
    context: Context,
    uri: Uri,
    publicId: String,
    mimeType: String,
    fileName: String,
    knownSizeBytes: Long?,
    workerBaseUrl: String,
    firebaseIdToken: String,
    installationId: String?,
    onProgress: (Float?) -> Unit,
  ): VideoUploadResult =
    VideoUploadResult.Error("Signed audio library upload is not available.")
}

class CloudinaryMediaStorageService(
  private val client: OkHttpClient = defaultOkHttpClient(),
  private val uploadEndpoint: String = CLOUDINARY_VIDEO_UPLOAD_ENDPOINT,
  private val imageUploadEndpoint: String = CLOUDINARY_IMAGE_UPLOAD_ENDPOINT,
) : MediaStorageService {

  override fun inspectLocalClip(context: Context, uri: Uri, source: ClipSource): LocalVideoClip {
    var name = "vynoza_clip.mp4"
    var size: Long? = null
    try {
      context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
        if (cursor.moveToFirst()) {
          if (nameIdx >= 0) {
            cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { name = it }
          }
          if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
            size = cursor.getLong(sizeIdx)
          }
        }
      }
    } catch (_: Exception) {
      // Retain safe fallback metadata if provider omits size/display columns
    }

    if (size == null) {
      size = resolveAssetLength(context.contentResolver, uri)
    }

    val mimeType = context.contentResolver.getType(uri)
    return LocalVideoClip(
      uri = uri,
      displayName = name,
      sizeBytes = size,
      mimeType = mimeType,
      source = source,
    )
  }

  override fun validateClipForUpload(context: Context, clip: LocalVideoClip): ClipValidationResult {
    val contentResolver = context.contentResolver
    val resolvedMime = resolveVideoMimeType(contentResolver, clip)
      ?: return ClipValidationResult.Invalid(
        "Unsupported file type. Please choose a valid video (MP4, MOV, WebM, or 3GP)."
      )

    if (!resolvedMime.startsWith("video/", ignoreCase = true)) {
      return ClipValidationResult.Invalid(
        "Only video files can be published to VYNOZA (detected: $resolvedMime)."
      )
    }

    val resolvedSize = clip.sizeBytes ?: resolveAssetLength(contentResolver, clip.uri)
    if (resolvedSize != null && resolvedSize <= 0L) {
      return ClipValidationResult.Invalid("The selected video file is empty or incomplete.")
    }
    if (resolvedSize != null && resolvedSize > MAX_VIDEO_SIZE_BYTES) {
      return ClipValidationResult.Invalid(
        "Video exceeds the 100 MB upload limit. Please select or record a shorter clip."
      )
    }

    val canOpenNonEmpty =
      try {
        contentResolver.openInputStream(clip.uri)?.use { stream ->
          if (resolvedSize != null) {
            true
          } else {
            stream.read() != -1
          }
        } ?: false
      } catch (_: SecurityException) {
        false
      } catch (_: Exception) {
        false
      }

    if (!canOpenNonEmpty) {
      return ClipValidationResult.Invalid(
        if (resolvedSize == null) {
          "The selected video file is empty or unreadable. Please select or record it again."
        } else {
          "Unable to read the selected video file. Please select or record it again."
        }
      )
    }

    return ClipValidationResult.Valid(resolvedMimeType = resolvedMime, sizeBytes = resolvedSize)
  }

  override suspend fun uploadVideo(
    context: Context,
    clip: LocalVideoClip,
    onProgress: (Float?) -> Unit,
  ): VideoUploadResult =
    uploadVideo(
      context = context,
      clip = clip,
      visibility = "public",
      workerBaseUrl = "",
      firebaseIdToken = null,
      installationId = null,
      onProgress = onProgress,
    )

  override suspend fun uploadVideo(
    context: Context,
    clip: LocalVideoClip,
    visibility: String,
    workerBaseUrl: String,
    firebaseIdToken: String?,
    installationId: String?,
    onProgress: (Float?) -> Unit,
  ): VideoUploadResult {
    val validation = validateClipForUpload(context, clip)
    if (validation is ClipValidationResult.Invalid) {
      return VideoUploadResult.Error(validation.reason)
    }
    val valid = validation as ClipValidationResult.Valid

    val cleanVisibility = visibility.trim().lowercase()
    if (cleanVisibility != "public" && cleanVisibility != "followers" && cleanVisibility != "private") {
      return VideoUploadResult.Error(
        "Unsupported video visibility '$cleanVisibility'. Choose public, followers, or private."
      )
    }
    val requiresProtectedUpload = cleanVisibility == "followers" || cleanVisibility == "private"
    val signedParams =
      if (requiresProtectedUpload) {
        requestSignedUploadParams(
          workerBaseUrl = workerBaseUrl,
          firebaseIdToken = firebaseIdToken.orEmpty(),
          visibility = cleanVisibility,
          installationId = installationId,
        ).getOrElse { err ->
          return VideoUploadResult.Error(
            err.message?.takeIf { it.isNotBlank() }
              ?: "Protected video upload failed: unable to obtain authenticated upload credentials."
          )
        }
      } else {
        null
      }

    val mediaType = valid.resolvedMimeType.toMediaTypeOrNull() ?: "video/mp4".toMediaType()
    val safeFileName = sanitizeFileName(clip.displayName, valid.resolvedMimeType)
    val streamingBody =
      UriStreamingRequestBody(
        contentResolver = context.contentResolver,
        uri = clip.uri,
        mediaType = mediaType,
        knownSizeBytes = valid.sizeBytes,
        maxAllowedBytes = MAX_VIDEO_SIZE_BYTES,
        onProgress = onProgress,
      )

    val request =
      if (requiresProtectedUpload) {
        val params =
          signedParams
            ?: return VideoUploadResult.Error(
              "Protected video upload aborted: authenticated upload credentials are missing."
            )
        if (!params.signed ||
          params.deliveryType != "authenticated" ||
          params.uploadType != "authenticated" ||
          params.apiKey.isBlank() ||
          params.timestamp.isBlank() ||
          params.signature.isBlank() ||
          params.folder.isBlank()
        ) {
          return VideoUploadResult.Error(
            "Protected video upload aborted: upload credentials are not authenticated."
          )
        }
        buildSignedAuthenticatedUploadRequest(
          fileName = safeFileName,
          fileBody = streamingBody,
          apiKey = params.apiKey,
          timestamp = params.timestamp,
          signature = params.signature,
          folder = params.folder,
          uploadType = params.uploadType,
        )
      } else {
        buildUnsignedUploadRequest(fileName = safeFileName, fileBody = streamingBody)
      }

    return try {
      onProgress(if (valid.sizeBytes != null && valid.sizeBytes > 0L) 0f else null)
      val result = executeCall(request, isAuthenticatedUpload = requiresProtectedUpload)
      // Final security guard before returning upload success for protected videos.
      if (requiresProtectedUpload && result is VideoUploadResult.Success) {
        if (result.deliveryType != "authenticated" ||
          result.secureUrl.isNotBlank() ||
          result.publicId.isBlank()
        ) {
          return VideoUploadResult.Error(
            "Protected video upload rejected: authenticated delivery was not confirmed."
          )
        }
      }
      result
    } catch (e: CancellationException) {
      throw e
    } catch (e: UnknownHostException) {
      VideoUploadResult.Error("No internet connection. Reconnect and try publishing again.")
    } catch (e: SocketTimeoutException) {
      VideoUploadResult.Error("Upload timed out due to a slow connection. Please try again.")
    } catch (e: IOException) {
      val reason = e.message?.takeIf { it.isNotBlank() } ?: "Network error while uploading video."
      VideoUploadResult.Error(reason)
    } catch (e: Exception) {
      VideoUploadResult.Error(
        e.localizedMessage ?: "Unexpected error while uploading video to Cloudinary."
      )
    }
  }

  override suspend fun uploadProfileImage(
    context: Context,
    uri: Uri,
    onProgress: (Float?) -> Unit,
  ): ImageUploadResult {
    val resolver = context.contentResolver
    val mimeType = resolveImageMimeType(resolver, uri)
      ?: return ImageUploadResult.Error("Please choose a valid JPEG, PNG, WebP, or HEIC image.")
    val sizeBytes = resolveAssetLength(resolver, uri)
    if (sizeBytes != null && sizeBytes <= 0L) {
      return ImageUploadResult.Error("The selected image file is empty.")
    }
    if (sizeBytes != null && sizeBytes > MAX_IMAGE_SIZE_BYTES) {
      return ImageUploadResult.Error("Profile image must be 10 MB or smaller.")
    }

    val mediaType = mimeType.toMediaTypeOrNull() ?: "image/jpeg".toMediaType()
    val ext =
      when (mimeType.lowercase()) {
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/heic" -> "heic"
        "image/heif" -> "heif"
        else -> MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)?.takeIf { it.isNotBlank() } ?: "jpg"
      }
    val fileBody =
      UriStreamingRequestBody(
        contentResolver = resolver,
        uri = uri,
        mediaType = mediaType,
        knownSizeBytes = sizeBytes,
        maxAllowedBytes = MAX_IMAGE_SIZE_BYTES,
        onProgress = onProgress,
      )
    val request =
      buildUnsignedAvatarUploadRequest(
        fileName = "vynoza_avatar.$ext",
        fileBody = fileBody,
      )

    return try {
      onProgress(if (sizeBytes != null && sizeBytes > 0L) 0f else null)
      when (
        val result =
          executeCall(
            request = request,
            isAuthenticatedUpload = false,
            expectedPreset = CLOUDINARY_AVATAR_PRESET,
          )
      ) {
        is VideoUploadResult.Success -> ImageUploadResult.Success(result.secureUrl, result.publicId)
        is VideoUploadResult.Error -> {
          val lowerMsg = result.message.lowercase()
          val isPresetIssue =
            lowerMsg.contains("upload preset not found") ||
              lowerMsg.contains("whitelisted") ||
              lowerMsg.contains("unsigned") ||
              lowerMsg.contains(CLOUDINARY_AVATAR_PRESET)
          val msg =
            if (isPresetIssue) {
              "Cloudinary upload failed: Upload preset '$CLOUDINARY_AVATAR_PRESET' was not found or is not set to Unsigned for Image uploads in cloud '$CLOUDINARY_CLOUD_NAME'."
            } else {
              result.message
            }
          ImageUploadResult.Error(msg)
        }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: UnknownHostException) {
      ImageUploadResult.Error("No internet connection. Reconnect and try uploading again.")
    } catch (e: SocketTimeoutException) {
      ImageUploadResult.Error("Profile image upload timed out. Please try again.")
    } catch (e: IOException) {
      ImageUploadResult.Error(
        e.message?.takeIf { it.isNotBlank() } ?: "Network error while uploading profile picture."
      )
    } catch (e: Exception) {
      ImageUploadResult.Error(
        e.localizedMessage ?: "Unexpected error while uploading profile picture to Cloudinary."
      )
    }
  }

  override suspend fun uploadEventImage(
    context: Context,
    uri: Uri,
    eventId: String,
    assetKind: String,
    onProgress: (Float?) -> Unit,
  ): ImageUploadResult {
    val cleanEventId =
      eventId.trim().replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(64).ifBlank { "event" }
    val cleanKind = if (assetKind.equals("logo", ignoreCase = true)) "logo" else "banner"
    val resolver = context.contentResolver
    val mimeType = resolveImageMimeType(resolver, uri)
      ?: return ImageUploadResult.Error("Please choose a valid JPEG, PNG, WebP, or HEIC image.")
    val sizeBytes = resolveAssetLength(resolver, uri)
    if (sizeBytes != null && sizeBytes <= 0L) {
      return ImageUploadResult.Error("The selected event image file is empty.")
    }
    if (sizeBytes != null && sizeBytes > MAX_IMAGE_SIZE_BYTES) {
      return ImageUploadResult.Error("Event image must be 10 MB or smaller.")
    }

    val mediaType = mimeType.toMediaTypeOrNull() ?: "image/jpeg".toMediaType()
    val ext =
      when (mimeType.lowercase()) {
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/heic" -> "heic"
        "image/heif" -> "heif"
        else -> MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)?.takeIf { it.isNotBlank() } ?: "jpg"
      }
    val fileBody =
      UriStreamingRequestBody(
        contentResolver = resolver,
        uri = uri,
        mediaType = mediaType,
        knownSizeBytes = sizeBytes,
        maxAllowedBytes = MAX_IMAGE_SIZE_BYTES,
        onProgress = onProgress,
      )
    val multipartBody =
      MultipartBody.Builder()
        .setType(MultipartBody.FORM)
        .addFormDataPart("upload_preset", CLOUDINARY_EVENT_PRESET)
        .addFormDataPart("folder", CLOUDINARY_EVENT_FOLDER)
        .addFormDataPart("file", "vynoza_${cleanEventId}_${cleanKind}.$ext", fileBody)
        .build()
    val request =
      Request.Builder()
        .url(imageUploadEndpoint)
        .post(multipartBody)
        .build()

    return try {
      onProgress(if (sizeBytes != null && sizeBytes > 0L) 0f else null)
      when (
        val result =
          executeCall(
            request = request,
            isAuthenticatedUpload = false,
            expectedPreset = CLOUDINARY_EVENT_PRESET,
          )
      ) {
        is VideoUploadResult.Success -> {
          val expectedPrefix = "https://res.cloudinary.com/$CLOUDINARY_CLOUD_NAME/image/upload/"
          val hasEventsFolder = result.secureUrl.contains("/$CLOUDINARY_EVENT_FOLDER/")
          if (!result.secureUrl.startsWith(expectedPrefix) || !hasEventsFolder) {
            ImageUploadResult.Error(
              "Upload succeeded outside '$CLOUDINARY_EVENT_FOLDER' on cloud '$CLOUDINARY_CLOUD_NAME'. Check preset '$CLOUDINARY_EVENT_PRESET'."
            )
          } else {
            ImageUploadResult.Success(result.secureUrl, result.publicId)
          }
        }
        is VideoUploadResult.Error -> {
          val lowerMsg = result.message.lowercase()
          val isPresetIssue =
            lowerMsg.contains("upload preset not found") ||
              lowerMsg.contains("whitelisted") ||
              lowerMsg.contains("unsigned") ||
              lowerMsg.contains(CLOUDINARY_EVENT_PRESET)
          val msg =
            if (isPresetIssue) {
              "Cloudinary upload failed: Create an Unsigned Image preset named '$CLOUDINARY_EVENT_PRESET' targeting folder '$CLOUDINARY_EVENT_FOLDER' in cloud '$CLOUDINARY_CLOUD_NAME'."
            } else {
              result.message
            }
          ImageUploadResult.Error(msg)
        }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: UnknownHostException) {
      ImageUploadResult.Error("No internet connection. Reconnect and try uploading again.")
    } catch (e: SocketTimeoutException) {
      ImageUploadResult.Error("Event image upload timed out. Please try again.")
    } catch (e: IOException) {
      ImageUploadResult.Error(
        e.message?.takeIf { it.isNotBlank() } ?: "Network error while uploading event image."
      )
    } catch (e: Exception) {
      ImageUploadResult.Error(
        e.localizedMessage ?: "Unexpected error while uploading event image to Cloudinary."
      )
    }
  }

  override suspend fun deleteRemoteVideoMedia(
    workerBaseUrl: String,
    firebaseIdToken: String,
    videoId: String,
    publicId: String,
    installationId: String?,
  ): Result<Boolean> {
    val cleanBase = PushDispatchClient.resolveConfiguredWorkerUrl(workerBaseUrl)
      ?: return Result.success(false)
    if (firebaseIdToken.isBlank() || publicId.isBlank() || videoId.isBlank()) {
      return Result.success(false)
    }

    val bodyJson =
      JSONObject().apply {
        put("videoId", videoId)
        put("publicId", publicId)
      }
    val requestBuilder =
      Request.Builder()
        .url("$cleanBase/media/delete")
        .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        .header("Authorization", "Bearer $firebaseIdToken")
        .header("Accept", "application/json")
    installationId?.trim()?.takeIf { it.isNotEmpty() }?.let {
      requestBuilder.header("X-Vynoza-Installation-Id", it)
    }
    val request = requestBuilder.build()

    return suspendCancellableCoroutine { continuation ->
      val call = client.newCall(request)
      continuation.invokeOnCancellation { call.cancel() }
      call.enqueue(
        object : Callback {
          override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) {
              continuation.resume(Result.failure(e))
            }
          }

          override fun onResponse(call: Call, response: Response) {
            response.use { res ->
              val bodyText = runCatching { res.body?.string().orEmpty() }.getOrDefault("")
              if (!continuation.isActive) return
              if (res.isSuccessful) {
                val deleted = runCatching { JSONObject(bodyText).optBoolean("deleted", false) }.getOrDefault(false)
                continuation.resume(Result.success(deleted))
              } else {
                continuation.resume(
                  Result.failure(IOException("Remote media cleanup failed (${res.code})"))
                )
              }
            }
          }
        }
      )
    }
  }

  private data class SignedUploadParams(
    val signed: Boolean,
    val apiKey: String,
    val timestamp: String,
    val signature: String,
    val folder: String,
    val deliveryType: String,
    val uploadType: String,
  )

  private suspend fun requestSignedUploadParams(
    workerBaseUrl: String,
    firebaseIdToken: String,
    visibility: String,
    installationId: String?,
  ): Result<SignedUploadParams> {
    val cleanBase = PushDispatchClient.resolveConfiguredWorkerUrl(workerBaseUrl)?.removeSuffix("/notify")?.trimEnd('/')
      ?: return Result.failure(
        IllegalStateException("Protected video uploads require a configured VYNOZA Worker URL.")
      )
    if (firebaseIdToken.isBlank()) {
      return Result.failure(
        IllegalStateException("Sign in again to authorize protected video uploads.")
      )
    }

    val bodyJson = JSONObject().apply { put("visibility", visibility) }
    val requestBuilder =
      Request.Builder()
        .url("$cleanBase/media/upload-signature")
        .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        .header("Authorization", "Bearer $firebaseIdToken")
        .header("Accept", "application/json")
    installationId?.trim()?.takeIf { it.isNotEmpty() }?.let {
      requestBuilder.header("X-Vynoza-Installation-Id", it)
    }
    val request = requestBuilder.build()

    return suspendCancellableCoroutine { continuation ->
      val call = client.newCall(request)
      continuation.invokeOnCancellation { call.cancel() }
      call.enqueue(
        object : Callback {
          override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) {
              continuation.resume(
                Result.failure(
                  IOException(
                    "Unable to reach the upload authorization server. Please check your connection and try again.",
                    e,
                  )
                )
              )
            }
          }

          override fun onResponse(call: Call, response: Response) {
            response.use { res ->
              val bodyText =
                try {
                  res.body?.string().orEmpty()
                } catch (e: IOException) {
                  if (continuation.isActive) {
                    continuation.resume(
                      Result.failure(
                        IOException("Failed to read upload authorization server response.", e)
                      )
                    )
                  }
                  return
                }
              if (!continuation.isActive) return
              if (!res.isSuccessful) {
                val serverError =
                  runCatching {
                    JSONObject(bodyText).optString("error", "").trim().takeIf { it.isNotBlank() }
                  }.getOrNull()
                val message =
                  when {
                    res.code == 401 || res.code == 403 ->
                      serverError ?: "Upload authorization denied (${res.code}). Please sign in again."
                    res.code == 503 ->
                      serverError ?: "Protected video upload signing is temporarily unavailable (503)."
                    else ->
                      serverError ?: "Protected upload authorization failed (HTTP ${res.code})."
                  }
                continuation.resume(Result.failure(IOException(message)))
                return
              }
              if (bodyText.isBlank()) {
                continuation.resume(
                  Result.failure(IOException("Upload authorization server returned an empty response."))
                )
                return
              }
              val parsed =
                try {
                  val json = JSONObject(bodyText)
                  if (json.opt("signed") != true) {
                    Result.failure(
                      IllegalStateException(
                        "Protected video upload rejected: authorization server returned an unsigned response."
                      )
                    )
                  } else {
                    val apiKey = json.optString("apiKey", "").trim()
                    val timestamp = json.optString("timestamp", "").trim()
                    val signature = json.optString("signature", "").trim()
                    val folder = json.optString("folder", "").trim()
                    val deliveryType = json.optString("deliveryType", "").trim().lowercase()
                    val uploadType = json.optString("uploadType", "").trim().lowercase()
                    when {
                      deliveryType != "authenticated" || uploadType != "authenticated" ->
                        Result.failure(
                          IllegalStateException(
                            "Protected video upload rejected: invalid delivery or upload type from authorization server."
                          )
                        )
                      apiKey.isBlank() || timestamp.isBlank() || signature.isBlank() || folder.isBlank() ->
                        Result.failure(
                          IllegalStateException(
                            "Protected video upload rejected: incomplete authenticated upload credentials."
                          )
                        )
                      !timestamp.all { it.isDigit() } ->
                        Result.failure(
                          IllegalStateException(
                            "Protected video upload rejected: invalid upload signature timestamp."
                          )
                        )
                      else ->
                        Result.success(
                          SignedUploadParams(
                            signed = true,
                            apiKey = apiKey,
                            timestamp = timestamp,
                            signature = signature,
                            folder = folder,
                            deliveryType = deliveryType,
                            uploadType = uploadType,
                          )
                        )
                    }
                  }
                } catch (e: Exception) {
                  Result.failure(
                    IOException("Upload authorization server returned invalid JSON.", e)
                  )
                }
              continuation.resume(parsed)
            }
          }
        }
      )
    }
  }

  override suspend fun resolveProtectedPlaybackMedia(
    workerBaseUrl: String,
    firebaseIdToken: String,
    videoId: String,
    installationId: String?,
    purpose: String,
  ): Result<ProtectedPlaybackMedia> {
    val cleanBase = PushDispatchClient.resolveConfiguredWorkerUrl(workerBaseUrl)?.removeSuffix("/notify")
      ?: return Result.failure(IllegalStateException("Media authorization server is not configured."))
    if (firebaseIdToken.isBlank() || videoId.isBlank()) {
      return Result.failure(IllegalStateException("Sign in again to play protected videos."))
    }

    val cleanPurpose = purpose.trim().lowercase().takeIf { it == "download" } ?: "playback"
    val bodyJson =
      JSONObject().apply {
        put("videoId", videoId.trim())
        put("purpose", cleanPurpose)
      }
    val requestBuilder =
      Request.Builder()
        .url("$cleanBase/media/playback-url")
        .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        .header("Authorization", "Bearer $firebaseIdToken")
        .header("Accept", "application/json")
    installationId?.trim()?.takeIf { it.isNotEmpty() }?.let {
      requestBuilder.header("X-Vynoza-Installation-Id", it)
    }
    val request = requestBuilder.build()

    return suspendCancellableCoroutine { continuation ->
      val call = client.newCall(request)
      continuation.invokeOnCancellation { call.cancel() }
      call.enqueue(
        object : Callback {
          override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) {
              continuation.resume(Result.failure(e))
            }
          }

          override fun onResponse(call: Call, response: Response) {
            response.use { res ->
              val bodyText = runCatching { res.body?.string().orEmpty() }.getOrDefault("")
              if (!continuation.isActive) return
              if (!res.isSuccessful) {
                val errMsg =
                  runCatching { JSONObject(bodyText).optString("error", "").takeIf { it.isNotBlank() } }
                    .getOrNull() ?: "Protected playback denied (${res.code})"
                continuation.resume(Result.failure(IOException(errMsg)))
                return
              }
              val parsed =
                runCatching {
                  val json = JSONObject(bodyText)
                  val url = json.optString("playbackUrl", "").trim()
                  require(url.startsWith("https://")) { "Invalid signed playback URL." }
                  ProtectedPlaybackMedia(
                    playbackUrl = url,
                    thumbnailUrl = json.optString("thumbnailUrl", "").trim().takeIf { it.startsWith("https://") },
                    deliveryType = json.optString("deliveryType", "authenticated").trim(),
                    downloadAllowed = json.optBoolean("downloadAllowed", true),
                  )
                }
              continuation.resume(parsed)
            }
          }
        }
      )
    }
  }

  private suspend fun executeCall(
    request: Request,
    isAuthenticatedUpload: Boolean = false,
    expectedPreset: String = CLOUDINARY_UPLOAD_PRESET,
  ): VideoUploadResult =
    suspendCancellableCoroutine { continuation ->
      val call = client.newCall(request)
      continuation.invokeOnCancellation { call.cancel() }

      call.enqueue(
        object : Callback {
          override fun onFailure(call: Call, e: IOException) {
            if (!continuation.isActive) return
            val result =
              when (e) {
                is UnknownHostException ->
                  VideoUploadResult.Error(
                    "No internet connection. Reconnect and try publishing again."
                  )
                is SocketTimeoutException ->
                  VideoUploadResult.Error(
                    "Upload timed out. Check your connection and try again."
                  )
                else ->
                  VideoUploadResult.Error(
                    e.message?.takeIf { it.isNotBlank() }
                      ?: "Network interruption during upload. Please try again."
                  )
              }
            continuation.resume(result)
          }

          override fun onResponse(call: Call, response: Response) {
            response.use { res ->
              val bodyText =
                try {
                  res.body?.string().orEmpty()
                } catch (e: IOException) {
                  if (continuation.isActive) {
                    continuation.resume(
                      VideoUploadResult.Error("Failed to read upload server response.")
                    )
                  }
                  return
                }
              if (continuation.isActive) {
                continuation.resume(
                  parseCloudinaryResponse(
                    statusCode = res.code,
                    responseBody = bodyText,
                    isAuthenticatedUpload = isAuthenticatedUpload,
                    expectedPreset = expectedPreset,
                  )
                )
              }
            }
          }
        }
      )
    }

  internal fun buildUnsignedUploadRequest(
    fileName: String,
    fileBody: RequestBody,
  ): Request {
    val multipartBody =
      MultipartBody.Builder()
        .setType(MultipartBody.FORM)
        .addFormDataPart("upload_preset", CLOUDINARY_UPLOAD_PRESET)
        .addFormDataPart("folder", CLOUDINARY_UPLOAD_FOLDER)
        .addFormDataPart("file", fileName, fileBody)
        .build()

    return Request.Builder()
      .url(uploadEndpoint)
      .post(multipartBody)
      .build()
  }

  internal fun buildUnsignedAvatarUploadRequest(
    fileName: String,
    fileBody: RequestBody,
  ): Request {
    val multipartBody =
      MultipartBody.Builder()
        .setType(MultipartBody.FORM)
        .addFormDataPart("upload_preset", CLOUDINARY_AVATAR_PRESET)
        .addFormDataPart("folder", CLOUDINARY_AVATAR_FOLDER)
        .addFormDataPart("file", fileName, fileBody)
        .build()

    return Request.Builder()
      .url(imageUploadEndpoint)
      .post(multipartBody)
      .build()
  }

  internal fun buildSignedAuthenticatedUploadRequest(
    fileName: String,
    fileBody: RequestBody,
    apiKey: String,
    timestamp: String,
    signature: String,
    folder: String = CLOUDINARY_UPLOAD_FOLDER,
    uploadType: String = "authenticated",
  ): Request {
    require(uploadType == "authenticated") {
      "Protected video uploads require uploadType='authenticated'."
    }
    require(apiKey.isNotBlank() && timestamp.isNotBlank() && signature.isNotBlank() && folder.isNotBlank()) {
      "Protected video uploads require complete signed upload credentials."
    }
    val multipartBody =
      MultipartBody.Builder()
        .setType(MultipartBody.FORM)
        .addFormDataPart("api_key", apiKey)
        .addFormDataPart("timestamp", timestamp)
        .addFormDataPart("signature", signature)
        .addFormDataPart("folder", folder)
        .addFormDataPart("type", uploadType)
        .addFormDataPart("file", fileName, fileBody)
        .build()

    return Request.Builder()
      .url(uploadEndpoint)
      .post(multipartBody)
      .build()
  }

  override suspend fun uploadSignedLibraryAudio(
    context: Context,
    uri: Uri,
    publicId: String,
    mimeType: String,
    fileName: String,
    knownSizeBytes: Long?,
    workerBaseUrl: String,
    firebaseIdToken: String,
    installationId: String?,
    onProgress: (Float?) -> Unit,
  ): VideoUploadResult {
    val cleanSize = knownSizeBytes ?: resolveAssetLength(context.contentResolver, uri)
    if (cleanSize != null && cleanSize > MAX_VIDEO_SIZE_BYTES) {
      return VideoUploadResult.Error("Audio file exceeds the 100 MB limit.")
    }
    val signatureResult =
      requestMusicUploadSignature(
        workerBaseUrl = workerBaseUrl,
        firebaseIdToken = firebaseIdToken,
        publicId = publicId,
        installationId = installationId,
      )
    val signature =
      signatureResult.getOrElse { err ->
        return VideoUploadResult.Error(
          err.message?.takeIf { it.isNotBlank() }
            ?: "Unable to obtain a signed audio upload token from the VYNOZA Worker."
        )
      }

    val mediaType =
      mimeType.trim().takeIf { it.isNotEmpty() }?.toMediaTypeOrNull()
        ?: "audio/mpeg".toMediaType()
    val safeFileName = sanitizeAudioFileName(fileName, mimeType)
    val requestBody =
      UriStreamingRequestBody(
        contentResolver = context.contentResolver,
        uri = uri,
        mediaType = mediaType,
        knownSizeBytes = cleanSize,
        maxAllowedBytes = MAX_VIDEO_SIZE_BYTES,
        onProgress = onProgress,
      )
    val request =
      buildSignedMusicUploadRequest(
        uploadUrl = signature.uploadEndpoint.ifBlank { uploadEndpoint },
        fileName = safeFileName,
        fileBody = requestBody,
        apiKey = signature.apiKey,
        timestamp = signature.timestamp,
        signature = signature.signature,
        folder = signature.folder,
        publicId = signature.publicId,
        overwrite = signature.overwrite,
        allowedFormats = signature.allowedFormats,
      )
    return executeCall(
      request = request,
      isAuthenticatedUpload = false,
      expectedPreset = "signed:${signature.folder}",
    )
  }

  internal fun buildSignedMusicUploadRequest(
    uploadUrl: String = uploadEndpoint,
    fileName: String,
    fileBody: RequestBody,
    apiKey: String,
    timestamp: String,
    signature: String,
    folder: String = CLOUDINARY_MUSIC_FOLDER,
    publicId: String,
    overwrite: String = "false",
    allowedFormats: String = "",
  ): Request {
    val builder =
      MultipartBody.Builder()
        .setType(MultipartBody.FORM)
        .addFormDataPart("api_key", apiKey)
        .addFormDataPart("timestamp", timestamp)
        .addFormDataPart("signature", signature)
        .addFormDataPart("folder", folder)
        .addFormDataPart("public_id", publicId)
        .addFormDataPart("overwrite", overwrite)
    if (allowedFormats.isNotBlank()) {
      builder.addFormDataPart("allowed_formats", allowedFormats)
    }
    val multipartBody =
      builder
        .addFormDataPart("file", fileName, fileBody)
        .build()

    return Request.Builder()
      .url(uploadUrl)
      .post(multipartBody)
      .build()
  }

  private suspend fun requestMusicUploadSignature(
    workerBaseUrl: String,
    firebaseIdToken: String,
    publicId: String,
    installationId: String?,
  ): Result<MusicUploadSignatureParams> {
    val cleanBase = PushDispatchClient.resolveConfiguredWorkerUrl(workerBaseUrl)?.removeSuffix("/notify")
      ?: return Result.failure(IllegalStateException("VYNOZA Worker URL is not configured."))
    if (firebaseIdToken.isBlank()) {
      return Result.failure(IllegalStateException("Sign in again to authorize audio uploads."))
    }

    val payload = JSONObject().apply { put("publicId", publicId.trim()) }
    val requestBuilder =
      Request.Builder()
        .url("$cleanBase/music/admin/upload-signature")
        .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        .header("Authorization", "Bearer $firebaseIdToken")
        .header("Accept", "application/json")
    installationId?.trim()?.takeIf { it.isNotEmpty() }?.let {
      requestBuilder.header("X-Vynoza-Installation-Id", it)
    }
    val request = requestBuilder.build()

    return suspendCancellableCoroutine { continuation ->
      val call = client.newCall(request)
      continuation.invokeOnCancellation { call.cancel() }
      call.enqueue(
        object : Callback {
          override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) {
              continuation.resume(Result.failure(e))
            }
          }

          override fun onResponse(call: Call, response: Response) {
            response.use { res ->
              val bodyText = runCatching { res.body?.string().orEmpty() }.getOrDefault("")
              if (!continuation.isActive) return
              if (!res.isSuccessful) {
                val errMsg =
                  runCatching { JSONObject(bodyText).optString("error", "").takeIf { it.isNotBlank() } }
                    .getOrNull() ?: "Worker signature request failed (${res.code})."
                continuation.resume(Result.failure(IOException(errMsg)))
                return
              }
              val parsed =
                runCatching {
                  val json = JSONObject(bodyText)
                  require(json.optBoolean("signed", false)) { "Worker did not return a signed upload token." }
                  val apiKey = json.optString("apiKey", "").trim()
                  val timestamp = json.optString("timestamp", "").trim()
                  val sig = json.optString("signature", "").trim()
                  val folder = json.optString("folder", CLOUDINARY_MUSIC_FOLDER).trim()
                  val signedPublicId = json.optString("publicId", publicId).trim()
                  val overwrite = json.optString("overwrite", "false").trim()
                  val allowedFormats = json.optString("allowedFormats", "").trim()
                  val endpoint = json.optString("uploadEndpoint", uploadEndpoint).trim().ifBlank { uploadEndpoint }
                  require(apiKey.isNotEmpty() && timestamp.isNotEmpty() && sig.isNotEmpty()) {
                    "Incomplete Cloudinary signature from Worker."
                  }
                  MusicUploadSignatureParams(
                    apiKey = apiKey,
                    timestamp = timestamp,
                    signature = sig,
                    folder = folder,
                    publicId = signedPublicId,
                    overwrite = overwrite,
                    allowedFormats = allowedFormats,
                    uploadEndpoint = endpoint,
                  )
                }
              continuation.resume(parsed)
            }
          }
        }
      )
    }
  }

  private fun sanitizeAudioFileName(rawName: String, mimeType: String): String {
    val trimmed = rawName.trim().replace(Regex("[^a-zA-Z0-9._-]"), "_")
    if (trimmed.isNotBlank() && trimmed.contains('.')) {
      return trimmed.take(80)
    }
    val ext =
      when (mimeType.lowercase()) {
        "audio/mp4", "audio/m4a", "audio/x-m4a", "audio/aac" -> "m4a"
        "audio/ogg", "application/ogg" -> "ogg"
        "audio/wav", "audio/x-wav" -> "wav"
        "audio/flac" -> "flac"
        else -> "mp3"
      }
    return "vynoza_audio.$ext"
  }

  private data class MusicUploadSignatureParams(
    val apiKey: String,
    val timestamp: String,
    val signature: String,
    val folder: String,
    val publicId: String,
    val overwrite: String,
    val allowedFormats: String,
    val uploadEndpoint: String,
  )

  internal companion object {
    const val CLOUDINARY_CLOUD_NAME = "idkq3e9l"
    const val CLOUDINARY_UPLOAD_PRESET = "vynoza_videos"
    const val CLOUDINARY_UPLOAD_FOLDER = "vynoza/videos"
    const val CLOUDINARY_AVATAR_PRESET = "vynoza_avatars"
    const val CLOUDINARY_AVATAR_FOLDER = "vynoza/avatars"
    const val CLOUDINARY_EVENT_PRESET = "vynoza_events"
    const val CLOUDINARY_EVENT_FOLDER = "vynoza/events"
    const val CLOUDINARY_MUSIC_FOLDER = "vynoza/music"
    const val CLOUDINARY_VIDEO_UPLOAD_ENDPOINT =
      "https://api.cloudinary.com/v1_1/$CLOUDINARY_CLOUD_NAME/video/upload"
    const val CLOUDINARY_IMAGE_UPLOAD_ENDPOINT =
      "https://api.cloudinary.com/v1_1/$CLOUDINARY_CLOUD_NAME/image/upload"
    const val MAX_VIDEO_SIZE_BYTES = 100L * 1024L * 1024L
    const val MAX_IMAGE_SIZE_BYTES = 10L * 1024L * 1024L

    private val SUPPORTED_IMAGE_MIME_TYPES =
      setOf("image/jpeg", "image/jpg", "image/png", "image/webp", "image/heic", "image/heif")

    private val SUPPORTED_EXTENSIONS =
      mapOf(
        "mp4" to "video/mp4",
        "m4v" to "video/mp4",
        "mov" to "video/quicktime",
        "webm" to "video/webm",
        "3gp" to "video/3gpp",
        "3gpp" to "video/3gpp",
        "mkv" to "video/x-matroska",
      )

    fun defaultOkHttpClient(): OkHttpClient =
      OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(180, TimeUnit.SECONDS)
        .build()

    internal fun parseCloudinaryResponse(
      statusCode: Int,
      responseBody: String,
      isAuthenticatedUpload: Boolean = false,
      expectedPreset: String = CLOUDINARY_UPLOAD_PRESET,
    ): VideoUploadResult {
      val json =
        try {
          if (responseBody.isBlank()) null else JSONObject(responseBody)
        } catch (_: Exception) {
          null
        }

      if (statusCode in 200..299) {
        if (json == null) {
          return VideoUploadResult.Error("Cloudinary returned an invalid response.")
        }
        val secureUrl = json.optString("secure_url", "").trim()
        val publicId = json.optString("public_id", "").trim()
        if (publicId.isEmpty()) {
          return VideoUploadResult.Error("Upload succeeded without a Cloudinary public_id.")
        }
        if (publicId.length > 500 || (!isAuthenticatedUpload && secureUrl.length > 500)) {
          return VideoUploadResult.Error(
            "Cloudinary metadata exceeded the supported 500-character storage limit."
          )
        }
        if (isAuthenticatedUpload) {
          val returnedType = json.optString("type", "").trim().lowercase()
          if (returnedType.isNotEmpty() && returnedType != "authenticated") {
            return VideoUploadResult.Error(
              "Cloudinary returned unexpected delivery type '$returnedType' for a protected video."
            )
          }
          if (secureUrl.isNotEmpty() &&
            (secureUrl.contains("/video/upload/", ignoreCase = true) ||
              secureUrl.contains("/image/upload/", ignoreCase = true))
          ) {
            return VideoUploadResult.Error(
              "Cloudinary returned a public delivery URL for a protected video."
            )
          }
          return VideoUploadResult.Success(
            secureUrl = "",
            publicId = publicId,
            deliveryType = "authenticated",
          )
        }
        if (!secureUrl.startsWith("https://")) {
          return VideoUploadResult.Error("Upload succeeded without a valid HTTPS playback URL.")
        }
        return VideoUploadResult.Success(
          secureUrl = secureUrl,
          publicId = publicId,
          deliveryType = "upload",
        )
      }

      val cloudinaryMessage =
        json?.optJSONObject("error")?.optString("message", "")?.trim()?.takeIf { it.isNotBlank() }
      val message =
        when {
          statusCode == 401 &&
            cloudinaryMessage?.startsWith("Unknown API key", ignoreCase = true) == true ->
            "Cloudinary upload failed (401): $cloudinaryMessage. " +
              "No api_key is sent in unsigned mode — verify that Cloud name '$CLOUDINARY_CLOUD_NAME' " +
              "matches your active Cloudinary Product Environment exactly and the preset is Unsigned."
          cloudinaryMessage != null -> "Cloudinary upload failed ($statusCode): $cloudinaryMessage"
          statusCode == 400 -> "Cloudinary rejected the file or upload preset ($statusCode)."
          statusCode == 401 || statusCode == 403 ->
            "Cloudinary upload preset '$expectedPreset' must allow unsigned uploads ($statusCode)."
          statusCode == 413 -> "File exceeds Cloudinary's maximum upload size."
          statusCode in 500..599 -> "Cloudinary service is temporarily unavailable ($statusCode)."
          else -> "Upload failed with HTTP $statusCode."
        }
      return VideoUploadResult.Error(message)
    }

    private fun resolveAssetLength(contentResolver: ContentResolver, uri: Uri): Long? {
      return try {
        contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
          afd.length.takeIf { it >= 0L }
        }
      } catch (_: Exception) {
        null
      }
    }

    private fun resolveImageMimeType(contentResolver: ContentResolver, uri: Uri): String? {
      val providerType = contentResolver.getType(uri)?.trim()?.takeIf { it.isNotEmpty() }
      if (providerType != null &&
        !providerType.equals("application/octet-stream", ignoreCase = true) &&
        !providerType.equals("image/*", ignoreCase = true)
      ) {
        if (!providerType.startsWith("image/", ignoreCase = true)) {
          return null
        }
        return providerType
      }
      val ext =
        MimeTypeMap.getFileExtensionFromUrl(uri.toString()).lowercase().takeIf { it.isNotBlank() }
      if (ext != null) {
        val mapped =
          when (ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "heic" -> "image/heic"
            "heif" -> "image/heif"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
          }
        if (mapped != null) {
          return if (mapped.startsWith("image/", ignoreCase = true)) mapped else null
        }
      }
      return "image/jpeg"
    }

    private fun resolveVideoMimeType(contentResolver: ContentResolver, clip: LocalVideoClip): String? {
      val providerType = clip.mimeType?.takeIf { it.isNotBlank() } ?: contentResolver.getType(clip.uri)
      if (!providerType.isNullOrBlank() && providerType != "application/octet-stream") {
        return providerType
      }
      val extensionFromName =
        clip.displayName.substringAfterLast('.', "").lowercase().takeIf { it.isNotBlank() }
      val extensionFromUri =
        MimeTypeMap.getFileExtensionFromUrl(clip.uri.toString()).lowercase().takeIf { it.isNotBlank() }
      val ext = extensionFromName ?: extensionFromUri ?: return null
      return SUPPORTED_EXTENSIONS[ext] ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
    }

    private fun sanitizeFileName(rawName: String, mimeType: String): String {
      val trimmed = rawName.trim().replace(Regex("[^a-zA-Z0-9._-]"), "_")
      if (trimmed.isNotBlank() && trimmed.contains('.')) {
        return trimmed.take(80)
      }
      val ext =
        when (mimeType.lowercase()) {
          "video/quicktime" -> "mov"
          "video/webm" -> "webm"
          "video/3gpp" -> "3gp"
          else -> "mp4"
        }
      return "vynoza_video.$ext"
    }
  }
}

private class UriStreamingRequestBody(
  private val contentResolver: ContentResolver,
  private val uri: Uri,
  private val mediaType: MediaType,
  private val knownSizeBytes: Long?,
  private val maxAllowedBytes: Long,
  private val onProgress: (Float?) -> Unit,
) : RequestBody() {

  override fun contentType(): MediaType = mediaType

  override fun contentLength(): Long = knownSizeBytes?.takeIf { it > 0L } ?: -1L

  override fun writeTo(sink: BufferedSink) {
    val input =
      contentResolver.openInputStream(uri)
        ?: throw IOException("Unable to open the selected file for upload.")

    input.use { stream ->
      val buffer = ByteArray(BUFFER_SIZE_BYTES)
      var totalWritten = 0L
      var lastReportedPercent = -1
      val expectedTotal = knownSizeBytes?.takeIf { it > 0L }

      while (true) {
        val read = stream.read(buffer)
        if (read == -1) break
        totalWritten += read
        if (totalWritten > maxAllowedBytes) {
          throw IOException("File exceeds the maximum upload limit.")
        }
        sink.write(buffer, 0, read)

        if (expectedTotal != null) {
          val fraction = (totalWritten.toDouble() / expectedTotal.toDouble()).toFloat().coerceIn(0f, 1f)
          val percent = (fraction * 100).toInt()
          if (percent != lastReportedPercent) {
            lastReportedPercent = percent
            onProgress(fraction)
          }
        } else {
          onProgress(null)
        }
      }

      if (totalWritten == 0L) {
        throw IOException("The selected file is empty.")
      }
      onProgress(1f)
    }
  }

  private companion object {
    const val BUFFER_SIZE_BYTES = 16 * 1024
  }
}
