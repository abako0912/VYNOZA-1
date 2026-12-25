package com.vynoza.app.ui.create

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.vynoza.app.BuildConfig
import com.vynoza.app.core.model.PostVisibility
import com.vynoza.app.data.preferences.VynozaPreferencesProvider
import com.vynoza.app.data.repository.UserRepository
import com.vynoza.app.data.repository.VideoRepository
import com.vynoza.app.data.service.ClipSource
import com.vynoza.app.data.service.ClipValidationResult
import com.vynoza.app.data.service.LocalVideoClip
import com.vynoza.app.data.service.MediaStorageService
import com.vynoza.app.data.service.VideoUploadResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

sealed interface PublishPostState {
  data object Idle : PublishPostState
  data class Uploading(val progress: Float?) : PublishPostState
  data object SavingPost : PublishPostState
  data class Success(val videoId: String, val playbackUrl: String) : PublishPostState
  data class Error(val message: String) : PublishPostState
}

private data class UploadedClipCache(
  val clipUri: String,
  val visibility: String,
  val secureUrl: String,
  val publicId: String,
  val deliveryType: String,
)

data class CreateUiState(
  val selectedClip: LocalVideoClip? = null,
  val validationError: String? = null,
  val caption: String = "",
  val visibility: String = "public",
  val publishState: PublishPostState = PublishPostState.Idle,
  val permissionDeniedNotice: Boolean = false,
) {
  val isPublishing: Boolean
    get() = publishState is PublishPostState.Uploading || publishState is PublishPostState.SavingPost
}

class CreateViewModel private constructor(
  private val mediaStorageService: MediaStorageService,
  private val currentUserId: String,
  private val authTokenProvider: suspend () -> String?,
  private val installationIdProvider: suspend (Context) -> String?,
  private val workerBaseUrlProvider: () -> String,
  private val postPublisherWithDelivery: suspend (
    caption: String,
    visibility: String,
    secureUrl: String,
    publicId: String,
    deliveryType: String,
  ) -> Result<String>,
) : ViewModel() {

  constructor(
    mediaStorageService: MediaStorageService,
    currentUserId: String,
    postPublisher: suspend (
      caption: String,
      visibility: String,
      secureUrl: String,
      publicId: String,
    ) -> Result<String> = { _, _, _, _ ->
      Result.failure(IllegalStateException("Video repository is not configured."))
    },
  ) : this(
    mediaStorageService = mediaStorageService,
    currentUserId = currentUserId,
    authTokenProvider = { null },
    installationIdProvider = { null },
    workerBaseUrlProvider = { "" },
    postPublisherWithDelivery = { caption, visibility, secureUrl, publicId, _ ->
      postPublisher(caption, visibility, secureUrl, publicId)
    },
  )

  constructor(
    mediaStorageService: MediaStorageService,
    videoRepository: VideoRepository,
    userRepository: UserRepository,
    currentUserId: String,
  ) : this(
    mediaStorageService = mediaStorageService,
    currentUserId = currentUserId,
    authTokenProvider = {
      runCatching { Firebase.auth.currentUser?.getIdToken(false)?.await()?.token?.trim() }.getOrNull()
    },
    installationIdProvider = { ctx ->
      runCatching { VynozaPreferencesProvider.get(ctx.applicationContext).getOrCreateInstallationId() }.getOrNull()
    },
    workerBaseUrlProvider = { BuildConfig.VYNOZA_PUSH_WORKER_URL },
    postPublisherWithDelivery = { caption, visibility, secureUrl, publicId, deliveryType ->
      videoRepository.publishVideoPost(
        userId = currentUserId,
        caption = caption,
        visibility = visibility,
        secureUrl = secureUrl,
        publicId = publicId,
        userRepository = userRepository,
        deliveryType = deliveryType,
      )
    },
  )

  private val _uiState = MutableStateFlow(CreateUiState())
  val uiState: StateFlow<CreateUiState> = _uiState.asStateFlow()

  private var uploadedClipCache: UploadedClipCache? = null

  fun onClipAcquired(context: Context, uri: Uri, source: ClipSource) {
    if (_uiState.value.isPublishing) return
    val clip = mediaStorageService.inspectLocalClip(context, uri, source)
    val validation = mediaStorageService.validateClipForUpload(context, clip)
    val validationError = (validation as? ClipValidationResult.Invalid)?.reason
    uploadedClipCache = null

    _uiState.value =
      CreateUiState(
        selectedClip = clip,
        validationError = validationError,
        caption = "",
        visibility = "public",
        publishState = PublishPostState.Idle,
        permissionDeniedNotice = false,
      )
  }

  fun onCaptionChanged(caption: String) {
    if (_uiState.value.isPublishing) return
    _uiState.update {
      it.copy(
        caption = caption.take(MAX_CAPTION_LENGTH),
        publishState = if (it.publishState is PublishPostState.Error) PublishPostState.Idle else it.publishState,
      )
    }
  }

  fun onVisibilitySelected(visibility: String) {
    if (_uiState.value.isPublishing) return
    val normalized = PostVisibility.fromWire(visibility.trim().lowercase()).wireValue
    _uiState.update { it.copy(visibility = normalized) }
  }

  fun prepareEditedClipForPublish(
    context: Context,
    uri: Uri,
    source: ClipSource,
    caption: String,
    visibility: String,
    autoPublish: Boolean = true,
  ) {
    if (_uiState.value.isPublishing) return
    val clip = mediaStorageService.inspectLocalClip(context, uri, source)
    val validation = mediaStorageService.validateClipForUpload(context, clip)
    val validationError = (validation as? ClipValidationResult.Invalid)?.reason
    val normalizedVisibility = PostVisibility.fromWire(visibility.trim().lowercase()).wireValue
    uploadedClipCache = null

    _uiState.value =
      CreateUiState(
        selectedClip = clip,
        validationError = validationError,
        caption = caption.take(MAX_CAPTION_LENGTH),
        visibility = normalizedVisibility,
        publishState = PublishPostState.Idle,
        permissionDeniedNotice = false,
      )
    if (autoPublish && validationError == null) {
      publishSelectedClip(context)
    }
  }

  fun publishSelectedClip(context: Context) {
    val snapshot = _uiState.value
    if (snapshot.isPublishing) return

    val clip = snapshot.selectedClip ?: run {
      _uiState.update {
        it.copy(publishState = PublishPostState.Error("Please record or select a video first."))
      }
      return
    }

    val validation = mediaStorageService.validateClipForUpload(context, clip)
    if (validation is ClipValidationResult.Invalid) {
      _uiState.update {
        it.copy(
          validationError = validation.reason,
          publishState = PublishPostState.Error(validation.reason),
        )
      }
      return
    }

    val cleanCaption = snapshot.caption.trim()
    if (cleanCaption.length > MAX_CAPTION_LENGTH) {
      _uiState.update {
        it.copy(
          publishState = PublishPostState.Error("Caption must be 300 characters or fewer.")
        )
      }
      return
    }

    viewModelScope.launch {
      try {
        val clipKey = clip.uri.toString()
        val requiresProtectedDelivery =
          snapshot.visibility == "followers" || snapshot.visibility == "private"
        val cached =
          uploadedClipCache?.takeIf {
            it.clipUri == clipKey &&
              (!requiresProtectedDelivery ||
                (it.deliveryType == "authenticated" && it.secureUrl.isBlank())) &&
              (it.visibility == snapshot.visibility ||
                (it.visibility != "public" && snapshot.visibility != "public" && it.deliveryType == "authenticated"))
          }

        val (secureUrl, publicId, deliveryType) =
          if (cached != null) {
            Triple(cached.secureUrl, cached.publicId, cached.deliveryType)
          } else {
            _uiState.update { it.copy(publishState = PublishPostState.Uploading(progress = 0f)) }
            val appCtx = context.applicationContext
            val idToken = authTokenProvider()
            val installationId = installationIdProvider(appCtx)
            when (
              val uploadResult =
                mediaStorageService.uploadVideo(
                  context = appCtx,
                  clip = clip,
                  visibility = snapshot.visibility,
                  workerBaseUrl = workerBaseUrlProvider(),
                  firebaseIdToken = idToken,
                  installationId = installationId,
                ) { progress ->
                  _uiState.update { current ->
                    if (current.publishState is PublishPostState.Uploading) {
                      current.copy(publishState = PublishPostState.Uploading(progress))
                    } else {
                      current
                    }
                  }
                }
            ) {
              is VideoUploadResult.Success -> {
                if (requiresProtectedDelivery &&
                  (uploadResult.deliveryType != "authenticated" || uploadResult.secureUrl.isNotBlank())
                ) {
                  _uiState.update {
                    it.copy(
                      publishState =
                        PublishPostState.Error(
                          "Protected video upload rejected: authenticated delivery was not confirmed."
                        )
                    )
                  }
                  return@launch
                }
                uploadedClipCache =
                  UploadedClipCache(
                    clipUri = clipKey,
                    visibility = snapshot.visibility,
                    secureUrl = uploadResult.secureUrl,
                    publicId = uploadResult.publicId,
                    deliveryType = uploadResult.deliveryType,
                  )
                Triple(uploadResult.secureUrl, uploadResult.publicId, uploadResult.deliveryType)
              }
              is VideoUploadResult.Error -> {
                _uiState.update {
                  it.copy(publishState = PublishPostState.Error(uploadResult.message))
                }
                return@launch
              }
            }
          }

        if (requiresProtectedDelivery && (deliveryType != "authenticated" || secureUrl.isNotBlank())) {
          _uiState.update {
            it.copy(
              publishState =
                PublishPostState.Error(
                  "Protected video cannot be published without authenticated media delivery."
                )
            )
          }
          return@launch
        }

        _uiState.update { it.copy(publishState = PublishPostState.SavingPost) }
        val saveResult =
          postPublisherWithDelivery(cleanCaption, snapshot.visibility, secureUrl, publicId, deliveryType)

        saveResult
          .onSuccess { videoId ->
            uploadedClipCache = null
            _uiState.update {
              it.copy(
                publishState = PublishPostState.Success(videoId = videoId, playbackUrl = secureUrl)
              )
            }
          }
          .onFailure { error ->
            _uiState.update {
              it.copy(
                publishState =
                  PublishPostState.Error(
                    error.localizedMessage ?: "Video uploaded, but saving the post to Firestore failed. Tap Publish Post to retry."
                  )
              )
            }
          }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        _uiState.update {
          it.copy(
            publishState =
              PublishPostState.Error(
                e.localizedMessage ?: "Failed to publish video post."
              )
          )
        }
      }
    }
  }

  fun onPermissionDenied() {
    _uiState.update { it.copy(permissionDeniedNotice = true) }
  }

  fun clearSelection() {
    if (_uiState.value.isPublishing) return
    uploadedClipCache = null
    _uiState.value = CreateUiState()
  }

  fun dismissPublishError() {
    if (_uiState.value.publishState is PublishPostState.Error) {
      _uiState.update { it.copy(publishState = PublishPostState.Idle) }
    }
  }

  private companion object {
    const val MAX_CAPTION_LENGTH = 300
  }
}
