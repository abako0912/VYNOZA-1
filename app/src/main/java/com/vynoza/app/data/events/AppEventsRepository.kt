package com.vynoza.app.data.events

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.SetOptions
import com.vynoza.app.R
import com.vynoza.app.core.events.AppEvent
import com.vynoza.app.core.events.AppEventTheme
import com.vynoza.app.core.events.AppLauncherIconKey
import com.vynoza.app.core.events.VynozaEventEvaluator
import com.vynoza.app.data.service.ImageUploadResult
import com.vynoza.app.data.service.MediaStorageService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.Date

data class EventUploadedAsset(
  val secureUrl: String,
  val publicId: String,
)

interface AppEventsSource {
  fun observeEnabledEvents(): Flow<List<AppEvent>>
  suspend fun listAllEvents(): Result<List<AppEvent>>
  suspend fun saveEvent(event: AppEvent, isNew: Boolean): Result<AppEvent>
  suspend fun setEventEnabled(event: AppEvent, enabled: Boolean): Result<Unit>
  suspend fun deleteEvent(eventId: String): Result<Unit>
  suspend fun uploadEventImage(
    context: Context,
    uri: Uri,
    eventId: String,
    assetKind: String,
    onProgress: (Float?) -> Unit = {},
  ): Result<EventUploadedAsset>
}

class AppEventsRepository internal constructor(
  private val firestoreProvider: () -> FirebaseFirestore,
  private val mediaStorageService: MediaStorageService,
  private val currentUserIdProvider: () -> String?,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) : AppEventsSource {

  constructor(
    context: Context,
    mediaStorageService: MediaStorageService,
    auth: FirebaseAuth? = null,
  ) : this(
    firestoreProvider = {
      val dbId = context.applicationContext.getString(R.string.firestore_database_id)
      FirebaseFirestore.getInstance(dbId)
    },
    mediaStorageService = mediaStorageService,
    currentUserIdProvider = {
      (auth ?: runCatching { Firebase.auth }.getOrNull())?.currentUser?.uid
    },
  )

  private fun requireUserId(): String =
    currentUserIdProvider()?.trim()?.takeIf { it.isNotEmpty() }
      ?: throw IllegalStateException("Sign in as an authorized VYNOZA admin to manage events.")

  override fun observeEnabledEvents(): Flow<List<AppEvent>> = callbackFlow {
    val registration =
      runCatching {
        firestoreProvider()
          .collection(COLLECTION_APP_EVENTS)
          .whereEqualTo("enabled", true)
          .limit(50)
          .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
            if (error != null) {
              Log.w(TAG, "Enabled events listener error: ${error.code} ${error.message}")
              close(error)
              return@addSnapshotListener
            }
            val events =
              snapshot?.documents
                ?.mapNotNull(::parseDocument)
                ?.filter { it.enabled && VynozaEventEvaluator.isValidEventConfig(it) }
                .orEmpty()
            // Avoid overwriting DataStore offline fallback with an uninitialized empty local cache snapshot.
            if (snapshot != null && snapshot.metadata.isFromCache && events.isEmpty()) {
              return@addSnapshotListener
            }
            trySend(events)
          }
      }.getOrElse { err ->
        close(err)
        return@callbackFlow
      }

    awaitClose { registration.remove() }
  }

  override suspend fun listAllEvents(): Result<List<AppEvent>> =
    withContext(ioDispatcher) {
      try {
        requireUserId()
        val snap =
          firestoreProvider()
            .collection(COLLECTION_APP_EVENTS)
            .limit(100)
            .get()
            .await()
        val events =
          snap.documents
            .mapNotNull(::parseDocument)
            .sortedWith(
              compareByDescending<AppEvent> { it.enabled }
                .thenByDescending { it.startAtMs }
                .thenByDescending { it.updatedAtMs }
            )
        Result.success(events)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.e(TAG, "listAllEvents failed at $COLLECTION_APP_EVENTS", e)
        Result.failure(mapFirestoreException(e, "load events"))
      }
    }

  override suspend fun saveEvent(event: AppEvent, isNew: Boolean): Result<AppEvent> =
    withContext(ioDispatcher) {
      try {
        val uid = requireUserId()
        val normalized =
          event.copy(
            eventId = event.eventId.trim(),
            title = event.title.trim(),
            greetingMessage = event.greetingMessage.trim(),
            bannerUrl = event.bannerUrl.trim(),
            festiveLogoUrl = event.festiveLogoUrl.trim(),
            bannerPublicId = event.bannerPublicId.trim(),
            festiveLogoPublicId = event.festiveLogoPublicId.trim(),
            updatedByUid = uid,
          )
        val validationErrors = VynozaEventEvaluator.validateForSave(normalized)
        if (validationErrors.isNotEmpty()) {
          return@withContext Result.failure(IllegalArgumentException(validationErrors.first()))
        }

        val docRef = firestoreProvider().collection(COLLECTION_APP_EVENTS).document(normalized.eventId)
        val payload =
          mutableMapOf<String, Any>(
            "eventId" to normalized.eventId,
            "title" to normalized.title,
            "greetingMessage" to normalized.greetingMessage,
            "bannerUrl" to normalized.bannerUrl,
            "festiveLogoUrl" to normalized.festiveLogoUrl,
            "bannerPublicId" to normalized.bannerPublicId,
            "festiveLogoPublicId" to normalized.festiveLogoPublicId,
            "themeKey" to normalized.theme.wireValue,
            "launcherIconKey" to normalized.launcherIconKey.wireValue,
            "startAt" to Timestamp(Date(normalized.startAtMs)),
            "endAt" to Timestamp(Date(normalized.endAtMs)),
            "enabled" to normalized.enabled,
            "updatedByUid" to uid,
            "updatedAt" to FieldValue.serverTimestamp(),
          )

        if (isNew) {
          payload["createdAt"] = FieldValue.serverTimestamp()
          docRef.set(payload).await()
        } else {
          // Omit createdAt on updates so Firestore's server-assigned Timestamp (including
          // sub-millisecond nanoseconds) remains untouched for incoming().createdAt == existing().createdAt.
          docRef.set(payload, SetOptions.merge()).await()
        }

        val savedSnap = runCatching { docRef.get().await() }.getOrNull()
        val nowMs = clockMs()
        val savedEvent =
          savedSnap?.let(::parseDocument)
            ?: normalized.copy(
              createdAtMs = if (normalized.createdAtMs > 0L) normalized.createdAtMs else nowMs,
              updatedAtMs = nowMs,
            )
        Result.success(savedEvent)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.e(TAG, "saveEvent failed at $COLLECTION_APP_EVENTS/${event.eventId}", e)
        Result.failure(mapFirestoreException(e, "save event"))
      }
    }

  override suspend fun setEventEnabled(event: AppEvent, enabled: Boolean): Result<Unit> =
    withContext(ioDispatcher) {
      saveEvent(event.copy(enabled = enabled), isNew = false).map { Unit }
    }

  override suspend fun deleteEvent(eventId: String): Result<Unit> =
    withContext(ioDispatcher) {
      try {
        requireUserId()
        val cleanId = eventId.trim()
        require(VynozaEventEvaluator.isValidEventId(cleanId)) { "Invalid event ID." }
        firestoreProvider()
          .collection(COLLECTION_APP_EVENTS)
          .document(cleanId)
          .delete()
          .await()
        Result.success(Unit)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.e(TAG, "deleteEvent failed at $COLLECTION_APP_EVENTS/$eventId", e)
        Result.failure(mapFirestoreException(e, "delete event"))
      }
    }

  override suspend fun uploadEventImage(
    context: Context,
    uri: Uri,
    eventId: String,
    assetKind: String,
    onProgress: (Float?) -> Unit,
  ): Result<EventUploadedAsset> =
    withContext(ioDispatcher) {
      try {
        requireUserId()
        when (
          val upload =
            mediaStorageService.uploadEventImage(
              context = context,
              uri = uri,
              eventId = eventId,
              assetKind = assetKind,
              onProgress = onProgress,
            )
        ) {
          is ImageUploadResult.Success -> {
            if (!VynozaEventEvaluator.isValidEventImageUrl(upload.secureUrl)) {
              Result.failure(
                IllegalStateException(
                  "Uploaded asset URL is outside vynoza/events on Cloudinary cloud idkq3e9l."
                )
              )
            } else {
              Result.success(EventUploadedAsset(upload.secureUrl, upload.publicId))
            }
          }
          is ImageUploadResult.Error -> Result.failure(IllegalStateException(upload.message))
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Result.failure(e)
      }
    }

  private fun parseDocument(doc: DocumentSnapshot): AppEvent? {
    val eventId = doc.getString("eventId")?.trim()?.takeIf { it.isNotEmpty() } ?: doc.id
    val title = doc.getString("title")?.trim().orEmpty()
    val greeting = doc.getString("greetingMessage")?.trim().orEmpty()
    val startAtMs = doc.getTimestamp("startAt")?.toDate()?.time ?: return null
    val endAtMs = doc.getTimestamp("endAt")?.toDate()?.time ?: return null
    if (title.isEmpty() || greeting.isEmpty()) return null
    return AppEvent(
      eventId = eventId,
      title = title,
      greetingMessage = greeting,
      bannerUrl = doc.getString("bannerUrl")?.trim().orEmpty(),
      festiveLogoUrl = doc.getString("festiveLogoUrl")?.trim().orEmpty(),
      bannerPublicId = doc.getString("bannerPublicId")?.trim().orEmpty(),
      festiveLogoPublicId = doc.getString("festiveLogoPublicId")?.trim().orEmpty(),
      theme = AppEventTheme.fromWire(doc.getString("themeKey")),
      launcherIconKey = AppLauncherIconKey.fromWire(doc.getString("launcherIconKey")),
      startAtMs = startAtMs,
      endAtMs = endAtMs,
      enabled = doc.getBoolean("enabled") == true,
      updatedByUid = doc.getString("updatedByUid")?.trim().orEmpty(),
      createdAtMs = doc.getTimestamp("createdAt")?.toDate()?.time ?: 0L,
      updatedAtMs = doc.getTimestamp("updatedAt")?.toDate()?.time ?: 0L,
    )
  }

  private fun mapFirestoreException(err: Exception, action: String): Exception {
    val fsErr = err as? FirebaseFirestoreException
    return if (fsErr?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
      SecurityException(
        "Permission denied while trying to $action. Verify your account is registered in library_admins and the latest firestore.rules are deployed.",
        err,
      )
    } else {
      err
    }
  }

  companion object {
    const val COLLECTION_APP_EVENTS = "app_events"
    private const val TAG = "VynozaAppEventsRepo"

    fun emptyFlow(): Flow<List<AppEvent>> = flowOf(emptyList())
  }
}
