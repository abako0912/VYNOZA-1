package com.vynoza.app.data.challenges

import android.content.Context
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
import com.vynoza.app.core.challenges.VynozaChallenge
import com.vynoza.app.core.challenges.VynozaChallengeEntry
import com.vynoza.app.core.challenges.VynozaChallengeEntryStatus
import com.vynoza.app.core.challenges.VynozaChallengeStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.Date

interface VynozaChallengesSource {
  fun observeEnabledChallenges(): Flow<List<VynozaChallenge>>
  fun observeEntries(challengeId: String): Flow<List<VynozaChallengeEntry>>
  fun observeApprovedEntries(challengeId: String): Flow<List<VynozaChallengeEntry>>
  fun observeMyEntry(challengeId: String): Flow<VynozaChallengeEntry?>
  suspend fun listAllChallenges(): Result<List<VynozaChallenge>>
  suspend fun saveChallenge(challenge: VynozaChallenge, isNew: Boolean): Result<VynozaChallenge>
  suspend fun setChallengeEnabled(challenge: VynozaChallenge, enabled: Boolean): Result<Unit>
  suspend fun deleteChallenge(challengeId: String): Result<Unit>
  suspend fun submitEntry(challengeId: String, videoId: String, caption: String): Result<VynozaChallengeEntry>
  suspend fun reviewEntry(entry: VynozaChallengeEntry, approved: Boolean): Result<Unit>
  suspend fun selectWinner(entry: VynozaChallengeEntry): Result<Unit>
}

class VynozaChallengesRepository internal constructor(
  private val firestoreProvider: () -> FirebaseFirestore,
  private val currentUserIdProvider: () -> String?,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) : VynozaChallengesSource {

  constructor(context: Context, auth: FirebaseAuth? = null) : this(
    firestoreProvider = {
      val dbId = context.applicationContext.getString(R.string.firestore_database_id)
      FirebaseFirestore.getInstance(dbId)
    },
    currentUserIdProvider = {
      (auth ?: runCatching { Firebase.auth }.getOrNull())?.currentUser?.uid
    },
  )

  private fun requireUserId(): String =
    currentUserIdProvider()?.trim()?.takeIf { it.isNotEmpty() }
      ?: throw IllegalStateException("Sign in to use VYNOZA Challenges.")

  override fun observeEnabledChallenges(): Flow<List<VynozaChallenge>> = callbackFlow {
    var enabledChallenges = emptyList<VynozaChallenge>()
    var completedChallenges = emptyList<VynozaChallenge>()
    fun emitChallenges() {
      trySend((enabledChallenges + completedChallenges)
        .distinctBy { it.id }
        .sortedWith(compareBy<VynozaChallenge> { it.startsAt?.toDate()?.time ?: Long.MAX_VALUE }
          .thenBy { it.title.lowercase() }))
    }
    val collection = firestoreProvider().collection(COLLECTION_CHALLENGES)
    val enabledRegistration = collection
      .whereEqualTo("enabled", true)
      .limit(100)
      .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
        if (error != null) {
          Log.w(TAG, "Enabled challenges listener failed: ${error.code}", error)
          close(error)
          return@addSnapshotListener
        }
        enabledChallenges = snapshot?.documents.orEmpty().mapNotNull(::parseChallenge)
        emitChallenges()
      }
    val completedRegistration = collection
      .whereIn("status", listOf(VynozaChallengeStatus.CLOSED.wireValue, VynozaChallengeStatus.COMPLETED.wireValue))
      .limit(100)
      .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
        if (error != null) {
          Log.w(TAG, "Completed challenges listener failed: ${error.code}", error)
          close(error)
          return@addSnapshotListener
        }
        completedChallenges = snapshot?.documents.orEmpty().mapNotNull(::parseChallenge)
        emitChallenges()
      }
    awaitClose {
      enabledRegistration.remove()
      completedRegistration.remove()
    }
  }

  override fun observeEntries(challengeId: String): Flow<List<VynozaChallengeEntry>> = callbackFlow {
    val cleanId = challengeId.trim()
    if (!isValidId(cleanId)) {
      trySend(emptyList())
      close()
      return@callbackFlow
    }
    val registration = firestoreProvider()
      .collection(COLLECTION_CHALLENGES)
      .document(cleanId)
      .collection(COLLECTION_ENTRIES)
      .limit(500)
      .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
        if (error != null) {
          Log.w(TAG, "Challenge entries listener failed: ${error.code}", error)
          close(error)
          return@addSnapshotListener
        }
        trySend(snapshot?.documents.orEmpty().mapNotNull(::parseEntry))
      }
    awaitClose { registration.remove() }
  }

  override fun observeApprovedEntries(challengeId: String): Flow<List<VynozaChallengeEntry>> = callbackFlow {
    val cleanId = challengeId.trim()
    if (!isValidId(cleanId)) {
      trySend(emptyList())
      close()
      return@callbackFlow
    }
    val registration = firestoreProvider()
      .collection(COLLECTION_CHALLENGES)
      .document(cleanId)
      .collection(COLLECTION_ENTRIES)
      .whereEqualTo("status", VynozaChallengeEntryStatus.APPROVED.wireValue)
      .limit(200)
      .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
        if (error != null) {
          Log.w(TAG, "Approved challenge entries listener failed: ${error.code}", error)
          close(error)
          return@addSnapshotListener
        }
        trySend(snapshot?.documents.orEmpty().mapNotNull(::parseEntry))
      }
    awaitClose { registration.remove() }
  }

  override fun observeMyEntry(challengeId: String): Flow<VynozaChallengeEntry?> = callbackFlow {
    val cleanId = challengeId.trim()
    val uid = currentUserIdProvider()?.trim().orEmpty()
    if (!isValidId(cleanId) || uid.isBlank()) {
      trySend(null)
      close()
      return@callbackFlow
    }
    val registration = firestoreProvider()
      .collection(COLLECTION_CHALLENGES)
      .document(cleanId)
      .collection(COLLECTION_ENTRIES)
      .document(uid)
      .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
        if (error != null) {
          Log.w(TAG, "Own challenge entry listener failed: ${error.code}", error)
          close(error)
          return@addSnapshotListener
        }
        trySend(snapshot?.takeIf { it.exists() }?.let(::parseEntry))
      }
    awaitClose { registration.remove() }
  }

  override suspend fun listAllChallenges(): Result<List<VynozaChallenge>> =
    withContext(ioDispatcher) {
      try {
        requireUserId()
        val docs = firestoreProvider().collection(COLLECTION_CHALLENGES).limit(200).get().await()
        Result.success(docs.documents.mapNotNull(::parseChallenge)
          .sortedByDescending { it.updatedAt?.toDate()?.time ?: 0L })
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.e(TAG, "listAllChallenges failed", e)
        Result.failure(mapFirestoreException(e, "load challenges"))
      }
    }

  override suspend fun saveChallenge(
    challenge: VynozaChallenge,
    isNew: Boolean,
  ): Result<VynozaChallenge> = withContext(ioDispatcher) {
    try {
      val uid = requireUserId()
      val normalized = challenge.copy(
        id = challenge.id.trim(),
        title = challenge.title.trim(),
        description = challenge.description.trim(),
        category = challenge.category.trim(),
      )
      val start = normalized.startsAt?.toDate()?.time
      val end = normalized.endsAt?.toDate()?.time
      require(isValidId(normalized.id)) { "Use a valid challenge ID (letters, numbers, _ or -)." }
      require(normalized.title.length in 3..80) { "Challenge title must be 3–80 characters." }
      require(normalized.description.length <= 1200) { "Challenge description is too long." }
      require(normalized.category.length in 2..40) { "Challenge category must be 2–40 characters." }
      require(start != null && end != null && start < end) { "Choose a valid start and end time." }
      require(normalized.mode in listOf("in_app_only", "open_upload")) { "Invalid challenge mode." }
      require(normalized.cadence in listOf("daily", "weekly", "monthly", "custom")) { "Invalid challenge schedule." }
      require(normalized.status in VynozaChallengeStatus.entries.map { it.wireValue }) { "Invalid challenge status." }

      val payload = mutableMapOf<String, Any>(
        "challengeId" to normalized.id,
        "title" to normalized.title,
        "description" to normalized.description,
        "category" to normalized.category,
        "mode" to normalized.mode,
        "cadence" to normalized.cadence,
        "status" to normalized.status,
        "enabled" to normalized.enabled,
        "startsAt" to Timestamp(Date(start)),
        "endsAt" to Timestamp(Date(end)),
        "updatedByUid" to uid,
        "updatedAt" to FieldValue.serverTimestamp(),
      )
      val doc = firestoreProvider().collection(COLLECTION_CHALLENGES).document(normalized.id)
      if (isNew) {
        payload["createdByUid"] = uid
        payload["createdAt"] = FieldValue.serverTimestamp()
        doc.set(payload).await()
      } else {
        doc.set(payload, SetOptions.merge()).await()
      }
      val saved = doc.get().await().let(::parseChallenge)
        ?: normalized.copy(createdByUid = if (isNew) uid else normalized.createdByUid)
      Result.success(saved)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.e(TAG, "saveChallenge failed for ${challenge.id}", e)
      Result.failure(mapFirestoreException(e, "save challenge"))
    }
  }

  override suspend fun setChallengeEnabled(
    challenge: VynozaChallenge,
    enabled: Boolean,
  ): Result<Unit> = saveChallenge(
    challenge.copy(enabled = enabled),
    isNew = false,
  ).map { Unit }

  override suspend fun deleteChallenge(challengeId: String): Result<Unit> =
    withContext(ioDispatcher) {
      try {
        requireUserId()
        val id = challengeId.trim()
        require(isValidId(id)) { "Invalid challenge ID." }
        val entries = firestoreProvider().collection(COLLECTION_CHALLENGES)
          .document(id).collection(COLLECTION_ENTRIES).limit(450).get().await()
        require(entries.isEmpty) {
          "This challenge already has entries. Close it instead of deleting it so participant records are preserved."
        }
        firestoreProvider().collection(COLLECTION_CHALLENGES).document(id).delete().await()
        Result.success(Unit)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Result.failure(mapFirestoreException(e, "delete challenge"))
      }
    }

  override suspend fun submitEntry(
    challengeId: String,
    videoId: String,
    caption: String,
  ): Result<VynozaChallengeEntry> = withContext(ioDispatcher) {
    try {
      val uid = requireUserId()
      val cleanChallengeId = challengeId.trim()
      val cleanVideoId = videoId.trim()
      val cleanCaption = caption.trim()
      require(isValidId(cleanChallengeId) && isValidId(cleanVideoId)) { "Invalid challenge or video." }
      require(cleanCaption.length <= 500) { "Entry caption must be 500 characters or fewer." }

      val db = firestoreProvider()
      val challengeDoc = db.collection(COLLECTION_CHALLENGES).document(cleanChallengeId).get().await()
      val challenge = parseChallenge(challengeDoc)
        ?: throw IllegalStateException("This challenge is no longer available.")
      require(challenge.isAcceptingEntries(clockMs())) { "This challenge is not accepting entries right now." }

      val videoDoc = db.collection("videos").document(cleanVideoId).get().await()
      val video = videoDoc.data ?: throw IllegalStateException("The selected video could not be found.")
      require(video["authorId"] == uid) { "You can only submit your own video." }
      require(video["status"] == "ready" && video["moderationHidden"] != true) {
        "This video is not eligible for a challenge."
      }
      require(video["visibility"] == "public") { "Challenge entries must be public videos." }
      if (challenge.mode == "in_app_only") {
        throw IllegalStateException(
          "VYNOZA Originals submissions are temporarily unavailable while secure in-app recording verification is being completed."
        )
      }

      val entry = VynozaChallengeEntry(
        id = uid,
        challengeId = cleanChallengeId,
        userId = uid,
        videoId = cleanVideoId,
        caption = cleanCaption,
        status = VynozaChallengeEntryStatus.PENDING.wireValue,
      )
      val payload = mapOf(
        "entryId" to uid,
        "challengeId" to cleanChallengeId,
        "userId" to uid,
        "videoId" to cleanVideoId,
        "caption" to cleanCaption,
        "status" to VynozaChallengeEntryStatus.PENDING.wireValue,
        "submittedAt" to FieldValue.serverTimestamp(),
      )
      db.collection(COLLECTION_CHALLENGES).document(cleanChallengeId)
        .collection(COLLECTION_ENTRIES).document(uid).set(payload).await()
      Result.success(entry)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.e(TAG, "submitEntry failed for challenge $challengeId", e)
      Result.failure(mapFirestoreException(e, "submit challenge entry"))
    }
  }

  override suspend fun reviewEntry(
    entry: VynozaChallengeEntry,
    approved: Boolean,
  ): Result<Unit> = withContext(ioDispatcher) {
    try {
      val uid = requireUserId()
      require(isValidId(entry.challengeId) && isValidId(entry.id)) { "Invalid challenge entry." }
      val ref = firestoreProvider().collection(COLLECTION_CHALLENGES)
        .document(entry.challengeId).collection(COLLECTION_ENTRIES).document(entry.id)
      ref.update(
        mapOf(
          "status" to if (approved) VynozaChallengeEntryStatus.APPROVED.wireValue
            else VynozaChallengeEntryStatus.REJECTED.wireValue,
          "reviewedByUid" to uid,
          "reviewedAt" to FieldValue.serverTimestamp(),
        )
      ).await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(mapFirestoreException(e, "review challenge entry"))
    }
  }

  override suspend fun selectWinner(entry: VynozaChallengeEntry): Result<Unit> =
    withContext(ioDispatcher) {
      try {
        val uid = requireUserId()
        require(isValidId(entry.challengeId) && isValidId(entry.id)) { "Invalid challenge entry." }
        val entries = firestoreProvider().collection(COLLECTION_CHALLENGES)
          .document(entry.challengeId).collection(COLLECTION_ENTRIES)
        // Firestore transactions can read document references, but not Query objects.
        // Fetch the bounded candidate set first, then re-read every candidate inside
        // the transaction before writing any winner metadata.
        val approvedCandidates = entries
          .whereEqualTo("status", VynozaChallengeEntryStatus.APPROVED.wireValue)
          .limit(500)
          .get()
          .await()
        require(approvedCandidates.size() < 500) {
          "This challenge has too many approved entries for safe winner selection. Contact VYNOZA support."
        }
        val candidateRefs = approvedCandidates.documents.map { it.reference }
        val challengeRef = firestoreProvider().collection(COLLECTION_CHALLENGES)
          .document(entry.challengeId)
        firestoreProvider().runTransaction { transaction ->
          val challengeSnapshot = transaction.get(challengeRef)
          val challengeStatus = challengeSnapshot.getString("status")
          require(challengeStatus == VynozaChallengeStatus.CLOSED.wireValue ||
            challengeStatus == VynozaChallengeStatus.COMPLETED.wireValue) {
            "Close or complete the challenge before selecting its winner."
          }
          val currentCandidates = candidateRefs.map { ref -> transaction.get(ref) }
          val target = currentCandidates.firstOrNull {
            it.id == entry.id && it.getString("status") == VynozaChallengeEntryStatus.APPROVED.wireValue
          } ?: throw IllegalStateException("Only an approved entry can be selected as the winner.")
          currentCandidates.filter {
            it.exists() && it.getString("status") == VynozaChallengeEntryStatus.APPROVED.wireValue
          }.forEach { document ->
            transaction.update(
              document.reference,
              mapOf(
                "winner" to (document.id == target.id),
                "winnerSelectedByUid" to uid,
                "winnerSelectedAt" to FieldValue.serverTimestamp(),
              ),
            )
          }
          Unit
        }.await()
        Result.success(Unit)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.e(TAG, "selectWinner failed for challenge ${entry.challengeId}", e)
        Result.failure(mapFirestoreException(e, "select challenge winner"))
      }
    }

  private fun parseChallenge(doc: DocumentSnapshot): VynozaChallenge? {
    val title = doc.getString("title")?.trim().orEmpty()
    val startsAt = doc.getTimestamp("startsAt") ?: return null
    val endsAt = doc.getTimestamp("endsAt") ?: return null
    if (title.isBlank()) return null
    return VynozaChallenge(
      id = doc.getString("challengeId")?.trim().takeUnless { it.isNullOrBlank() } ?: doc.id,
      title = title,
      description = doc.getString("description").orEmpty(),
      category = doc.getString("category").orEmpty(),
      mode = doc.getString("mode") ?: "in_app_only",
      cadence = doc.getString("cadence") ?: "custom",
      status = doc.getString("status") ?: "upcoming",
      enabled = doc.getBoolean("enabled") == true,
      startsAt = startsAt,
      endsAt = endsAt,
      createdByUid = doc.getString("createdByUid").orEmpty(),
      createdAt = doc.getTimestamp("createdAt"),
      updatedAt = doc.getTimestamp("updatedAt"),
    )
  }

  private fun parseEntry(doc: DocumentSnapshot): VynozaChallengeEntry? {
    val challengeId = doc.getString("challengeId")?.trim().orEmpty()
    val userId = doc.getString("userId")?.trim().orEmpty()
    val videoId = doc.getString("videoId")?.trim().orEmpty()
    if (challengeId.isBlank() || userId.isBlank() || videoId.isBlank()) return null
    return VynozaChallengeEntry(
      id = doc.getString("entryId")?.trim().takeUnless { it.isNullOrBlank() } ?: doc.id,
      challengeId = challengeId,
      userId = userId,
      videoId = videoId,
      caption = doc.getString("caption").orEmpty(),
      status = doc.getString("status") ?: VynozaChallengeEntryStatus.PENDING.wireValue,
      reviewedByUid = doc.getString("reviewedByUid").orEmpty(),
      winner = doc.getBoolean("winner") == true,
      winnerSelectedByUid = doc.getString("winnerSelectedByUid").orEmpty(),
      winnerSelectedAt = doc.getTimestamp("winnerSelectedAt"),
      submittedAt = doc.getTimestamp("submittedAt"),
      reviewedAt = doc.getTimestamp("reviewedAt"),
    )
  }

  private fun isValidId(value: String): Boolean =
    value.length in 1..128 && value.matches(Regex("^[a-zA-Z0-9_-]+$"))

  private fun mapFirestoreException(err: Exception, action: String): Exception {
    val fsErr = err as? FirebaseFirestoreException
    return if (fsErr?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
      SecurityException(
        "Permission denied while trying to $action. Verify the signed-in account's VYNOZA admin access and deployed firestore.rules.",
        err,
      )
    } else err
  }

  companion object {
    const val COLLECTION_CHALLENGES = "vynoza_challenges"
    const val COLLECTION_ENTRIES = "entries"
    private const val TAG = "VynozaChallengesRepo"
  }
}
