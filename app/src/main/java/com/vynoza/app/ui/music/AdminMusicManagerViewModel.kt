package com.vynoza.app.ui.music

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vynoza.app.data.music.AdminMusicSource
import com.vynoza.app.data.music.AudioPreviewPlaybackState
import com.vynoza.app.data.music.LibraryTrackSaveInput
import com.vynoza.app.data.music.MusicAdminStatus
import com.vynoza.app.data.music.PickedAudioMetadata
import com.vynoza.app.data.music.StudioAudioPreviewController
import com.vynoza.app.data.music.VynozaLibraryTrack
import com.vynoza.app.data.service.VideoUploadResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

enum class AdminUploadItemStatus {
  QUEUED,
  UPLOADING,
  SAVING,
  DONE,
  FAILED,
  DUPLICATE_SKIPPED,
}

data class AdminMusicUploadItem(
  val queueId: String,
  val trackId: String,
  val uriString: String,
  val displayName: String,
  val fileSizeBytes: Long,
  val mimeType: String,
  val durationSeconds: Int,
  val sha256: String,
  val title: String,
  val artistName: String,
  val genre: String,
  val mood: String = "",
  val published: Boolean = true,
  val status: AdminUploadItemStatus = AdminUploadItemStatus.QUEUED,
  val progress: Float = 0f,
  val errorMessage: String? = null,
  val duplicateReason: String? = null,
  val isExactHashDuplicate: Boolean = false,
  val uploadedStreamUrl: String? = null,
  val uploadedCloudinaryPublicId: String? = null,
)

data class AdminMusicManagerUiState(
  val adminStatus: MusicAdminStatus? = null,
  val isVerifyingOwner: Boolean = true,
  val ownerErrorMessage: String? = null,
  val isLoadingCatalog: Boolean = false,
  val isInspectingSelection: Boolean = false,
  val isProcessingQueue: Boolean = false,
  val catalogTracks: List<VynozaLibraryTrack> = emptyList(),
  val uploadQueue: List<AdminMusicUploadItem> = emptyList(),
  val searchQuery: String = "",
  val bannerMessage: String? = null,
  val isBannerError: Boolean = false,
  val busyTrackIds: Set<String> = emptySet(),
) {
  val filteredCatalogTracks: List<VynozaLibraryTrack>
    get() {
      val needle = searchQuery.trim().lowercase()
      if (needle.isEmpty()) return catalogTracks
      return catalogTracks.filter { track ->
        track.title.lowercase().contains(needle) ||
          track.artistName.lowercase().contains(needle) ||
          track.genre.lowercase().contains(needle) ||
          track.mood.lowercase().contains(needle)
      }
    }

  val totalQueueCount: Int
    get() = uploadQueue.count { it.status != AdminUploadItemStatus.DUPLICATE_SKIPPED }

  val completedQueueCount: Int
    get() = uploadQueue.count { it.status == AdminUploadItemStatus.DONE }

  val failedQueueCount: Int
    get() = uploadQueue.count { it.status == AdminUploadItemStatus.FAILED }

  val pendingQueueCount: Int
    get() =
      uploadQueue.count {
        it.status == AdminUploadItemStatus.QUEUED ||
          it.status == AdminUploadItemStatus.UPLOADING ||
          it.status == AdminUploadItemStatus.SAVING
      }

  val overallQueueProgress: Float
    get() {
      val active = uploadQueue.filter { it.status != AdminUploadItemStatus.DUPLICATE_SKIPPED }
      if (active.isEmpty()) return 0f
      val sum =
        active.sumOf { item ->
          when (item.status) {
            AdminUploadItemStatus.DONE -> 1.0
            AdminUploadItemStatus.SAVING -> 0.96
            AdminUploadItemStatus.UPLOADING -> item.progress.coerceIn(0f, 0.95f).toDouble()
            AdminUploadItemStatus.QUEUED,
            AdminUploadItemStatus.FAILED,
            AdminUploadItemStatus.DUPLICATE_SKIPPED -> 0.0
          }
        }
      return (sum / active.size).toFloat().coerceIn(0f, 1f)
    }
}

class AdminMusicManagerViewModel(
  private val adminRepository: AdminMusicSource,
  private val audioPreview: StudioAudioPreviewController? = null,
) : ViewModel() {

  private val _uiState = MutableStateFlow(AdminMusicManagerUiState())
  val uiState: StateFlow<AdminMusicManagerUiState> = _uiState.asStateFlow()

  val previewState: StateFlow<AudioPreviewPlaybackState> =
    audioPreview?.state ?: MutableStateFlow(AudioPreviewPlaybackState())

  private var queueJob: Job? = null
  private var accessJob: Job? = null
  private var catalogJob: Job? = null
  private var hasLoadedCatalog = false

  init {
    refreshAccessAndCatalog()
  }

  fun refreshAccessAndCatalog() {
    accessJob?.cancel()
    accessJob =
      viewModelScope.launch {
        _uiState.update { it.copy(isVerifyingOwner = true, ownerErrorMessage = null) }
        adminRepository
          .checkAdminStatus()
          .onSuccess { status ->
            _uiState.update {
              it.copy(
                adminStatus = status,
                isVerifyingOwner = false,
                ownerErrorMessage =
                  when {
                    !status.ownerConfigured ->
                      "LIBRARY_OWNER_UID is not configured on the Cloudflare Worker yet."
                    !status.isOwner ->
                      "This account (${status.uid.take(8)}…) is not authorized to manage the VYNOZA music library."
                    else -> null
                  },
              )
            }
            if (status.isOwner) {
              reloadCatalogSuspending()
            }
          }
          .onFailure { err ->
            _uiState.update {
              it.copy(
                isVerifyingOwner = false,
                ownerErrorMessage = err.localizedMessage ?: "Unable to verify music manager permissions.",
              )
            }
          }
      }
  }

  fun loadCatalog() {
    catalogJob?.cancel()
    catalogJob = viewModelScope.launch { reloadCatalogSuspending() }
  }

  private suspend fun reloadCatalogSuspending(): List<VynozaLibraryTrack>? {
    _uiState.update { it.copy(isLoadingCatalog = true) }
    val result = adminRepository.listAllTracks()
    result
      .onSuccess { tracks ->
        hasLoadedCatalog = true
        _uiState.update {
          it.copy(
            isLoadingCatalog = false,
            catalogTracks = tracks,
          )
        }
      }
      .onFailure { err ->
        _uiState.update {
          it.copy(
            isLoadingCatalog = false,
            bannerMessage = err.localizedMessage ?: "Failed to load music catalog.",
            isBannerError = true,
          )
        }
      }
    return result.getOrNull()
  }

  fun updateSearchQuery(query: String) {
    _uiState.update { it.copy(searchQuery = query) }
  }

  fun clearBanner() {
    _uiState.update { it.copy(bannerMessage = null, isBannerError = false) }
  }

  fun enqueuePickedUris(
    context: Context,
    uris: List<Uri>,
  ) {
    if (uris.isEmpty()) return
    val status = _uiState.value.adminStatus
    if (status != null && !status.isOwner) {
      _uiState.update {
        it.copy(
          bannerMessage = "Only the verified library owner can upload audio tracks.",
          isBannerError = true,
        )
      }
      return
    }
    if (status != null && !status.cloudinaryConfigured) {
      _uiState.update {
        it.copy(
          bannerMessage =
            "Worker signing secrets (CLOUDINARY_API_KEY / CLOUDINARY_API_SECRET) are not configured yet.",
          isBannerError = true,
        )
      }
      return
    }

    val appCtx = context.applicationContext
    viewModelScope.launch {
      _uiState.update { it.copy(isInspectingSelection = true, bannerMessage = null, isBannerError = false) }
      accessJob?.takeIf { it.isActive }?.join()
      val verifiedStatus = _uiState.value.adminStatus
      if (verifiedStatus != null && !verifiedStatus.isOwner) {
        _uiState.update {
          it.copy(
            isInspectingSelection = false,
            bannerMessage = "Only the verified library owner can upload audio tracks.",
            isBannerError = true,
          )
        }
        return@launch
      }
      if (verifiedStatus != null && !verifiedStatus.cloudinaryConfigured) {
        _uiState.update {
          it.copy(
            isInspectingSelection = false,
            bannerMessage =
              "Worker signing secrets (CLOUDINARY_API_KEY / CLOUDINARY_API_SECRET) are not configured yet.",
            isBannerError = true,
          )
        }
        return@launch
      }
      catalogJob?.takeIf { it.isActive }?.join()
      if (!hasLoadedCatalog) {
        reloadCatalogSuspending()
      }

      val addedItems = mutableListOf<AdminMusicUploadItem>()
      var skippedInspectionErrors = 0

      for (uri in uris) {
        val inspected = adminRepository.inspectPickedAudio(appCtx, uri)
        inspected
          .onSuccess { meta ->
            val currentCatalog = _uiState.value.catalogTracks
            val currentQueue = _uiState.value.uploadQueue + addedItems
            val dupCheck = findDuplicateMatch(meta, currentCatalog, currentQueue)
            val generatedTrackId = buildTrackId(meta.sha256)
            val item =
              AdminMusicUploadItem(
                queueId = UUID.randomUUID().toString(),
                trackId = generatedTrackId,
                uriString = meta.uriString,
                displayName = meta.displayName,
                fileSizeBytes = meta.fileSizeBytes,
                mimeType = meta.mimeType,
                durationSeconds = meta.durationSeconds,
                sha256 = meta.sha256,
                title = meta.title,
                artistName = meta.artistName,
                genre = meta.genre,
                mood = "",
                published = true,
                status =
                  if (dupCheck != null) {
                    AdminUploadItemStatus.DUPLICATE_SKIPPED
                  } else {
                    AdminUploadItemStatus.QUEUED
                  },
                duplicateReason = dupCheck?.reason,
                isExactHashDuplicate = dupCheck?.exactHash == true,
              )
            addedItems.add(item)
          }
          .onFailure { err ->
            skippedInspectionErrors++
            addedItems.add(
              AdminMusicUploadItem(
                queueId = UUID.randomUUID().toString(),
                trackId = buildTrackId(),
                uriString = uri.toString(),
                displayName = uri.lastPathSegment ?: "Selected audio",
                fileSizeBytes = 0L,
                mimeType = "audio/mpeg",
                durationSeconds = 0,
                sha256 = "",
                title = uri.lastPathSegment ?: "Unsupported File",
                artistName = "VYNOZA Sound",
                genre = "Electronic",
                status = AdminUploadItemStatus.FAILED,
                errorMessage = err.localizedMessage ?: "Unable to read audio file.",
              )
            )
          }
      }

      _uiState.update { state ->
        val queuedCount = addedItems.count { it.status == AdminUploadItemStatus.QUEUED }
        val dupCount = addedItems.count { it.status == AdminUploadItemStatus.DUPLICATE_SKIPPED }
        val summary =
          buildString {
            if (queuedCount > 0) append("Queued $queuedCount track${if (queuedCount == 1) "" else "s"}")
            if (dupCount > 0) {
              if (isNotEmpty()) append(" • ")
              append("Skipped $dupCount duplicate${if (dupCount == 1) "" else "s"}")
            }
            if (skippedInspectionErrors > 0) {
              if (isNotEmpty()) append(" • ")
              append("$skippedInspectionErrors unreadable")
            }
          }.takeIf { it.isNotBlank() }

        state.copy(
          isInspectingSelection = false,
          uploadQueue = state.uploadQueue + addedItems,
          bannerMessage = summary,
          isBannerError = queuedCount == 0 && skippedInspectionErrors > 0,
        )
      }

      if (addedItems.any { it.status == AdminUploadItemStatus.QUEUED }) {
        ensureQueueRunning(appCtx)
      }
    }
  }

  fun overrideDuplicateAndQueue(
    context: Context,
    queueId: String,
  ) {
    val target = _uiState.value.uploadQueue.firstOrNull { it.queueId == queueId } ?: return
    if (target.isExactHashDuplicate || target.sha256.isBlank() || target.durationSeconds <= 0) return
    _uiState.update { state ->
      state.copy(
        uploadQueue =
          state.uploadQueue.map { item ->
            if (item.queueId == queueId) {
              item.copy(
                status = AdminUploadItemStatus.QUEUED,
                duplicateReason = null,
                errorMessage = null,
                progress = 0f,
              )
            } else {
              item
            }
          }
      )
    }
    ensureQueueRunning(context.applicationContext)
  }

  fun updateQueuedItemMetadata(
    queueId: String,
    title: String,
    artistName: String,
    genre: String,
    mood: String,
    published: Boolean,
  ) {
    val cleanTitle = title.trim().take(120)
    val cleanArtist = artistName.trim().take(100).ifBlank { "VYNOZA Sound" }
    val cleanGenre = genre.trim().take(50).ifBlank { "Electronic" }
    val cleanMood = mood.trim().take(50)
    if (cleanTitle.isBlank()) return

    _uiState.update { state ->
      state.copy(
        uploadQueue =
          state.uploadQueue.map { item ->
            if (item.queueId == queueId) {
              item.copy(
                title = cleanTitle,
                artistName = cleanArtist,
                genre = cleanGenre,
                mood = cleanMood,
                published = published,
              )
            } else {
              item
            }
          }
      )
    }
  }

  fun retryQueueItem(
    context: Context,
    queueId: String,
  ) {
    var canRetry = false
    _uiState.update { state ->
      state.copy(
        uploadQueue =
          state.uploadQueue.map { item ->
            if (item.queueId == queueId &&
              item.status == AdminUploadItemStatus.FAILED &&
              item.sha256.isNotBlank() &&
              item.durationSeconds > 0
            ) {
              canRetry = true
              item.copy(
                status = AdminUploadItemStatus.QUEUED,
                progress = 0f,
                errorMessage = null,
              )
            } else {
              item
            }
          }
      )
    }
    if (canRetry) {
      ensureQueueRunning(context.applicationContext)
    }
  }

  fun retryAllFailed(context: Context) {
    var retried = 0
    _uiState.update { state ->
      state.copy(
        uploadQueue =
          state.uploadQueue.map { item ->
            if (item.status == AdminUploadItemStatus.FAILED &&
              item.sha256.isNotBlank() &&
              item.durationSeconds > 0
            ) {
              retried++
              item.copy(
                status = AdminUploadItemStatus.QUEUED,
                progress = 0f,
                errorMessage = null,
              )
            } else {
              item
            }
          }
      )
    }
    if (retried > 0) {
      ensureQueueRunning(context.applicationContext)
    }
  }

  fun removeQueueItem(queueId: String) {
    _uiState.update { state ->
      state.copy(
        uploadQueue =
          state.uploadQueue.filterNot {
            it.queueId == queueId &&
              it.status != AdminUploadItemStatus.UPLOADING &&
              it.status != AdminUploadItemStatus.SAVING
          }
      )
    }
  }

  fun clearFinishedQueueItems() {
    _uiState.update { state ->
      state.copy(
        uploadQueue =
          state.uploadQueue.filterNot {
            it.status == AdminUploadItemStatus.DONE ||
              it.status == AdminUploadItemStatus.DUPLICATE_SKIPPED
          }
      )
    }
  }

  fun saveCatalogTrackMetadata(
    track: VynozaLibraryTrack,
    title: String,
    artistName: String,
    genre: String,
    mood: String,
    published: Boolean,
  ) {
    val cleanTitle = title.trim().take(120)
    val cleanArtist = artistName.trim().take(100)
    val cleanGenre = genre.trim().take(50)
    if (cleanTitle.isBlank() || cleanArtist.isBlank() || cleanGenre.isBlank()) {
      _uiState.update {
        it.copy(
          bannerMessage = "Title, artist name, and genre are required.",
          isBannerError = true,
        )
      }
      return
    }
    if (track.id in _uiState.value.busyTrackIds) return

    viewModelScope.launch {
      _uiState.update { it.copy(busyTrackIds = it.busyTrackIds + track.id) }
      try {
        adminRepository
          .saveTrackMetadata(
            LibraryTrackSaveInput(
              trackId = track.id,
              title = cleanTitle,
              artistName = cleanArtist,
              genre = cleanGenre,
              mood = mood.trim().take(50),
              durationSeconds = track.durationSeconds,
              fileSizeBytes = track.fileSizeBytes,
              mimeType = track.mimeType,
              sha256 = track.sha256,
              streamUrl = track.streamUrl,
              cloudinaryPublicId = track.cloudinaryPublicId,
              artworkUrl = track.artworkUrl,
              published = published,
            )
          )
          .onSuccess { updated ->
            _uiState.update { state ->
              state.copy(
                catalogTracks =
                  state.catalogTracks.map { existing ->
                    if (existing.id == updated.id) updated else existing
                  },
                bannerMessage = "Saved changes to \"${updated.title}\".",
                isBannerError = false,
              )
            }
          }
          .onFailure { err ->
            _uiState.update {
              it.copy(
                bannerMessage = err.localizedMessage ?: "Failed to update track metadata.",
                isBannerError = true,
              )
            }
          }
      } finally {
        _uiState.update { it.copy(busyTrackIds = it.busyTrackIds - track.id) }
      }
    }
  }

  fun toggleTrackPublished(track: VynozaLibraryTrack) {
    saveCatalogTrackMetadata(
      track = track,
      title = track.title,
      artistName = track.artistName,
      genre = track.genre,
      mood = track.mood,
      published = !track.published,
    )
  }

  fun deleteCatalogTrack(track: VynozaLibraryTrack) {
    if (track.id in _uiState.value.busyTrackIds) return
    if (previewState.value.activeTrackId == track.id) {
      audioPreview?.stop()
    }
    viewModelScope.launch {
      _uiState.update { it.copy(busyTrackIds = it.busyTrackIds + track.id) }
      try {
        adminRepository
          .deleteTrack(track.id, track.cloudinaryPublicId)
          .onSuccess {
            _uiState.update { state ->
              state.copy(
                catalogTracks = state.catalogTracks.filterNot { it.id == track.id },
                bannerMessage = "Deleted \"${track.title}\" from Cloudinary and Firestore.",
                isBannerError = false,
              )
            }
          }
          .onFailure { err ->
            _uiState.update {
              it.copy(
                bannerMessage = err.localizedMessage ?: "Failed to delete \"${track.title}\".",
                isBannerError = true,
              )
            }
          }
      } finally {
        _uiState.update { it.copy(busyTrackIds = it.busyTrackIds - track.id) }
      }
    }
  }

  fun togglePreview(track: VynozaLibraryTrack) {
    val controller = audioPreview ?: return
    val current = controller.state.value
    val playableTrack = track.toMusicTrack().copy(isStreamable = track.streamUrl.isNotBlank())
    if (current.activeTrackId == track.id && (current.isPlaying || current.isBuffering)) {
      controller.pause()
    } else if (current.activeTrackId == track.id) {
      controller.resume()
    } else {
      controller.playPreview(playableTrack, 0L, playableTrack.durationMs)
    }
  }

  private fun ensureQueueRunning(appContext: Context) {
    if (queueJob?.isActive == true) return
    queueJob =
      viewModelScope.launch {
        _uiState.update { it.copy(isProcessingQueue = true) }
        try {
          while (true) {
            val next =
              _uiState.value.uploadQueue.firstOrNull { it.status == AdminUploadItemStatus.QUEUED }
                ?: break
            processSingleQueueItem(appContext, next.queueId)
          }
        } finally {
          _uiState.update { it.copy(isProcessingQueue = false) }
        }
      }
  }

  private suspend fun processSingleQueueItem(
    appContext: Context,
    queueId: String,
  ) {
    val initial = _uiState.value.uploadQueue.firstOrNull { it.queueId == queueId } ?: return
    val existingStreamUrl = initial.uploadedStreamUrl?.takeIf { it.isNotBlank() }
    val existingPublicId = initial.uploadedCloudinaryPublicId?.takeIf { it.isNotBlank() }

    val (resolvedStreamUrl, resolvedPublicId) =
      if (existingStreamUrl != null && existingPublicId != null) {
        existingStreamUrl to existingPublicId
      } else {
        _uiState.update { state ->
          state.copy(
            uploadQueue =
              state.uploadQueue.map {
                if (it.queueId == queueId) {
                  it.copy(status = AdminUploadItemStatus.UPLOADING, progress = 0.02f, errorMessage = null)
                } else {
                  it
                }
              }
          )
        }

        val firstAttempt = uploadWithProgress(appContext, queueId, initial)
        val finalAttempt =
          if (firstAttempt is VideoUploadResult.Error &&
            firstAttempt.message.startsWith("Cloudinary upload failed", ignoreCase = true) &&
            firstAttempt.message.contains("already exists", ignoreCase = true) &&
            initial.trackId.startsWith("vyz_")
          ) {
            val freshCatalog = reloadCatalogSuspending() ?: _uiState.value.catalogTracks
            if (freshCatalog.none { it.id == initial.trackId }) {
              val cleanupResult =
                adminRepository.deleteTrack(
                  trackId = initial.trackId,
                  cloudinaryPublicId = "vynoza/music/${initial.trackId}",
                )
              if (cleanupResult.isSuccess) {
                uploadWithProgress(appContext, queueId, initial)
              } else {
                firstAttempt
              }
            } else {
              firstAttempt
            }
          } else {
            firstAttempt
          }

        when (finalAttempt) {
          is VideoUploadResult.Success -> finalAttempt.secureUrl to finalAttempt.publicId
          is VideoUploadResult.Error -> {
            _uiState.update { state ->
              state.copy(
                uploadQueue =
                  state.uploadQueue.map {
                    if (it.queueId == queueId) {
                      it.copy(
                        status = AdminUploadItemStatus.FAILED,
                        progress = 0f,
                        errorMessage = finalAttempt.message,
                      )
                    } else {
                      it
                    }
                  }
              )
            }
            return
          }
        }
      }

    // Read latest edited metadata just before saving to Firestore and cache the completed Cloudinary asset
    val latest = _uiState.value.uploadQueue.firstOrNull { it.queueId == queueId } ?: initial
    _uiState.update { state ->
      state.copy(
        uploadQueue =
          state.uploadQueue.map {
            if (it.queueId == queueId) {
              it.copy(
                status = AdminUploadItemStatus.SAVING,
                progress = 0.96f,
                uploadedStreamUrl = resolvedStreamUrl,
                uploadedCloudinaryPublicId = resolvedPublicId,
              )
            } else {
              it
            }
          }
      )
    }

    val saveResult =
      adminRepository.saveTrackMetadata(
        LibraryTrackSaveInput(
          trackId = latest.trackId,
          title = latest.title,
          artistName = latest.artistName,
          genre = latest.genre,
          mood = latest.mood,
          durationSeconds = latest.durationSeconds,
          fileSizeBytes = latest.fileSizeBytes,
          mimeType = latest.mimeType,
          sha256 = latest.sha256,
          streamUrl = resolvedStreamUrl,
          cloudinaryPublicId = resolvedPublicId,
          artworkUrl = null,
          published = latest.published,
        )
      )

    saveResult
      .onSuccess { savedTrack ->
        _uiState.update { state ->
          val updatedCatalog =
            (listOf(savedTrack) + state.catalogTracks.filterNot { it.id == savedTrack.id })
          state.copy(
            catalogTracks = updatedCatalog,
            uploadQueue =
              state.uploadQueue.map {
                if (it.queueId == queueId) {
                  it.copy(
                    status = AdminUploadItemStatus.DONE,
                    progress = 1f,
                    errorMessage = null,
                  )
                } else {
                  it
                }
              },
          )
        }
      }
      .onFailure { err ->
        _uiState.update { state ->
          state.copy(
            uploadQueue =
              state.uploadQueue.map {
                if (it.queueId == queueId) {
                  it.copy(
                    status = AdminUploadItemStatus.FAILED,
                    progress = 0f,
                    errorMessage = err.localizedMessage ?: "Failed to save track metadata.",
                  )
                } else {
                  it
                }
              }
          )
        }
      }
  }

  private suspend fun uploadWithProgress(
    appContext: Context,
    queueId: String,
    item: AdminMusicUploadItem,
  ): VideoUploadResult =
    adminRepository.uploadAudioFile(
      context = appContext,
      uri = Uri.parse(item.uriString),
      publicId = item.trackId,
      mimeType = item.mimeType,
      fileName = item.displayName,
      sizeBytes = item.fileSizeBytes,
    ) { fraction ->
      if (fraction != null) {
        _uiState.update { state ->
          state.copy(
            uploadQueue =
              state.uploadQueue.map {
                if (it.queueId == queueId && it.status == AdminUploadItemStatus.UPLOADING) {
                  it.copy(progress = (fraction * 0.92f).coerceIn(0.02f, 0.92f))
                } else {
                  it
                }
              }
          )
        }
      }
    }

  override fun onCleared() {
    super.onCleared()
    audioPreview?.release()
  }

  private data class DuplicateMatch(
    val reason: String,
    val exactHash: Boolean,
  )

  private fun findDuplicateMatch(
    candidate: PickedAudioMetadata,
    catalogTracks: List<VynozaLibraryTrack>,
    queueItems: List<AdminMusicUploadItem>,
  ): DuplicateMatch? {
    val hash = candidate.sha256.trim().lowercase()
    if (hash.isNotEmpty()) {
      catalogTracks.firstOrNull { it.sha256.equals(hash, ignoreCase = true) }?.let { match ->
        return DuplicateMatch(
          reason = "Exact audio file already in library (\"${match.title}\")",
          exactHash = true,
        )
      }
      queueItems.firstOrNull {
        it.status != AdminUploadItemStatus.DUPLICATE_SKIPPED &&
          it.sha256.equals(hash, ignoreCase = true)
      }?.let { match ->
        return DuplicateMatch(
          reason = "Exact audio file already queued (\"${match.title}\")",
          exactHash = true,
        )
      }
    }

    val normalizedTitle = normalizeTitle(candidate.title)
    catalogTracks.firstOrNull { existing ->
      normalizeTitle(existing.title) == normalizedTitle &&
        kotlin.math.abs(existing.durationSeconds - candidate.durationSeconds) <= 2
    }?.let { match ->
      return DuplicateMatch(
        reason = "Similar title & duration as \"${match.title}\" (${match.durationSeconds}s)",
        exactHash = false,
      )
    }

    queueItems.firstOrNull { existing ->
      existing.status != AdminUploadItemStatus.DUPLICATE_SKIPPED &&
        normalizeTitle(existing.title) == normalizedTitle &&
        kotlin.math.abs(existing.durationSeconds - candidate.durationSeconds) <= 2
    }?.let { match ->
      return DuplicateMatch(
        reason = "Similar title & duration already queued (\"${match.title}\")",
        exactHash = false,
      )
    }

    return null
  }

  companion object {
    private val SHA256_HEX_REGEX = Regex("^[a-f0-9]{64}$")

    internal fun normalizeTitle(raw: String): String =
      raw.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()

    internal fun buildTrackId(sha256: String? = null): String {
      val cleanHash = sha256?.trim()?.lowercase().orEmpty()
      if (SHA256_HEX_REGEX.matches(cleanHash)) {
        return "vyz_${cleanHash.take(24)}"
      }
      return "vyz_${UUID.randomUUID().toString().replace("-", "").take(20)}"
    }
  }
}
