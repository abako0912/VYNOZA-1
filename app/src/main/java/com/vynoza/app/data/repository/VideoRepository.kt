package com.vynoza.app.data.repository

import android.content.Context
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import com.vynoza.app.BuildConfig
import com.vynoza.app.R
import com.vynoza.app.core.error.OperationType
import com.vynoza.app.core.error.handleFirestoreError
import com.vynoza.app.core.model.PostVisibility
import com.vynoza.app.core.model.StoryPost
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoComment
import com.vynoza.app.core.model.VideoPost
import java.util.Date
import com.vynoza.app.data.preferences.VynozaPreferencesProvider
import com.vynoza.app.data.service.CloudinaryMediaStorageService
import com.vynoza.app.data.service.MediaStorageService
import com.vynoza.app.push.NoOpPushDispatchScheduler
import com.vynoza.app.push.PushDispatchClient
import com.vynoza.app.push.PushDispatchScheduler
import com.vynoza.app.push.PushNotificationDispatchRequest
import com.vynoza.app.push.SessionSyncStatus
import com.vynoza.app.push.WorkManagerPushDispatchScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

interface VynozaVideoSource {
  fun observePublicFeed(): Flow<List<VideoPost>>
  fun observeUserVideos(userId: String): Flow<List<VideoPost>>
  fun observeUserPublicVideos(userId: String, limit: Long = 24L): Flow<List<VideoPost>>
  fun observeUserVisibleVideos(
    userId: String,
    includeFollowers: Boolean,
    limit: Long = 24L,
  ): Flow<List<VideoPost>> =
    observeUserPublicVideos(userId, limit)

  fun observeLikedVideoIds(userId: String): Flow<Set<String>>
  suspend fun toggleVideoLike(
    userId: String,
    videoId: String,
    expectedCurrentlyLiked: Boolean? = null,
    actorUsername: String? = null,
  ): Result<Boolean>

  fun observeVideoComments(videoId: String): Flow<List<VideoComment>>
  suspend fun addComment(
    userId: String,
    videoId: String,
    text: String,
  ): Result<VideoComment>

  suspend fun addCommentReply(
    userId: String,
    videoId: String,
    text: String,
    parentComment: VideoComment? = null,
  ): Result<VideoComment> = addComment(userId, videoId, text)

  suspend fun deleteComment(
    userId: String,
    videoId: String,
    commentId: String,
  ): Result<Unit>

  fun observeSavedVideoIds(userId: String): Flow<List<String>>
  suspend fun toggleVideoSave(
    userId: String,
    videoId: String,
    expectedCurrentlySaved: Boolean? = null,
  ): Result<Boolean>

  fun observeRepostedVideoIds(userId: String): Flow<List<String>> = flowOf(emptyList())

  suspend fun toggleVideoRepost(
    userId: String,
    video: VideoPost,
    expectedCurrentlyReposted: Boolean? = null,
  ): Result<Boolean> = Result.success(false)

  fun observeActiveStories(
    viewerUserId: String? = null,
    followedUserIds: Set<String> = emptySet(),
  ): Flow<List<StoryPost>> = flowOf(emptyList())

  suspend fun publishVideoStory(
    userId: String,
    video: VideoPost,
    caption: String = video.caption,
  ): Result<String> = Result.success("")

  suspend fun getVideoById(videoId: String): Result<VideoPost?>

  suspend fun updateVideoPost(
    userId: String,
    videoId: String,
    caption: String,
    visibility: String,
  ): Result<Unit> = Result.success(Unit)

  suspend fun deleteVideoPostWithCleanup(
    userId: String,
    videoId: String,
    workerBaseUrl: String = BuildConfig.VYNOZA_PUSH_WORKER_URL,
  ): Result<Unit> = Result.success(Unit)

  suspend fun fetchFollowedUsersExclusivePosts(followedUserIds: Set<String>): List<VideoPost> =
    emptyList()

  suspend fun resolveVideoPlaybackMedia(
    video: VideoPost,
    purpose: String = "playback",
  ): Result<com.vynoza.app.data.service.ProtectedPlaybackMedia> {
    val url =
      video.playbackUrl?.trim()?.takeIf { it.isNotBlank() }
        ?: return Result.failure(IllegalStateException("Video playback URL unavailable."))
    return Result.success(
      com.vynoza.app.data.service.ProtectedPlaybackMedia(
        playbackUrl = url,
        thumbnailUrl = null,
        deliveryType = video.deliveryType,
      )
    )
  }

  suspend fun fetchNextPublicFeedPage(
    excludedVideoIds: Set<String>,
    pageSize: Int = DEFAULT_FEED_PAGE_SIZE,
    rotationSeed: Long = 0L,
  ): List<VideoPost> = emptyList()

  fun resetPublicFeedPagination() {}

  companion object {
    const val DEFAULT_FEED_PAGE_SIZE = 20
  }
}

@OptIn(ExperimentalCoroutinesApi::class)
class VideoRepository(
  private val db: FirebaseFirestore,
  private val auth: FirebaseAuth = Firebase.auth,
  private val pushDispatchScheduler: PushDispatchScheduler = NoOpPushDispatchScheduler,
  private val mediaStorageService: MediaStorageService = CloudinaryMediaStorageService(),
  private val installationIdProvider: suspend () -> String? = { null },
  private val pushDispatchClient: PushDispatchClient = PushDispatchClient(),
  private val sessionSyncStatusFlow: Flow<SessionSyncStatus>? = null,
  private val workerBaseUrl: String = BuildConfig.VYNOZA_PUSH_WORKER_URL,
  private val currentUserIdProvider: () -> String? = { auth.currentUser?.uid },
  private val idTokenProvider: suspend () -> String? = {
    auth.currentUser?.getIdToken(false)?.await()?.token?.trim()
  },
) : VynozaVideoSource {
  constructor(context: Context) : this(
    db =
      FirebaseFirestore.getInstance(
        context.applicationContext.getString(R.string.firestore_database_id)
      ),
    pushDispatchScheduler = WorkManagerPushDispatchScheduler(context.applicationContext),
    installationIdProvider = {
      VynozaPreferencesProvider.get(context.applicationContext).getOrCreateInstallationId()
    },
  )

  private val playbackMediaCache = java.util.concurrent.ConcurrentHashMap<String, com.vynoza.app.data.service.ProtectedPlaybackMedia>()
  @Volatile private var cachedEligibleAuthors: List<String> = emptyList()
  @Volatile private var cachedBlockedAuthors: Set<String> = emptySet()
  private val authorPageCursors = java.util.concurrent.ConcurrentHashMap<String, DocumentSnapshot>()
  private val exhaustedAuthors = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

  private fun requireUserId(): String =
    currentUserIdProvider()
      ?: throw IllegalStateException("User must be signed in before accessing videos.")

  override fun observePublicFeed(): Flow<List<VideoPost>> = flow {
    val uid = currentUserIdProvider()
    if (uid == null) {
      emitAll(
        db.collection("users_public")
          .whereEqualTo("discoverable", true)
          .whereEqualTo("privateAccount", false)
          .limit(INITIAL_AUTHORS_WINDOW_LIMIT.toLong())
          .snapshots()
          .map { snapshot ->
            snapshot
              .toObjects(
                UserPublicProfile::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
              )
              .filter { it.discoverable && !it.privateAccount }
              .mapNotNull { profile ->
                profile.userId.ifBlank { profile.id }.trim().takeIf { it.isNotEmpty() }
              }
              .distinct()
          }
          .catch { error ->
            val firestoreError =
              generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) {
              currentCoroutineContext().ensureActive()
            }
            emit(emptyList())
          }
          .flatMapLatest { authorIds ->
            if (authorIds.isEmpty()) {
              flowOf(emptyList())
            } else {
              val perAuthorFlows =
                authorIds.map { authorId ->
                  db.collection("videos")
                    .whereEqualTo("authorId", authorId)
                    .whereEqualTo("visibility", "public")
                    .limit(INITIAL_PER_AUTHOR_VIDEOS_LIMIT)
                    .snapshots()
                    .map { snapshot ->
                      snapshot
                        .toObjects(
                          VideoPost::class.java,
                          DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                        )
                        .filter {
                          !it.moderationHidden && it.visibility == PostVisibility.EVERYONE.wireValue
                        }
                    }
                    .catch { error ->
                      val firestoreError =
                        generateSequence(error) { it.cause }
                          .filterIsInstance<FirebaseFirestoreException>()
                          .firstOrNull()
                      if (firestoreError == null && error is CancellationException) {
                        currentCoroutineContext().ensureActive()
                      }
                      emit(emptyList())
                    }
                }
              combine(perAuthorFlows) { creatorLists ->
                creatorLists
                  .asSequence()
                  .flatMap { it.asSequence() }
                  .distinctBy { it.id }
                  .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                  .take(INITIAL_FEED_CAP)
                  .toList()
              }
            }
          }
      )
      return@flow
    }
    val syncTriggerFlow: Flow<SessionSyncStatus?> =
      sessionSyncStatusFlow
        ?.filter { status -> status.userId == uid && !status.isSyncing && status.isSynced }
        ?.distinctUntilChangedBy { status -> status.revision }
        ?: flowOf(null)

    val discoverableCreatorsFlow =
      syncTriggerFlow
        .flatMapLatest { status ->
          flow {
            if (status != null && status.userId != uid) {
              emit(emptyList())
              return@flow
            }
            val ids =
              withTimeoutOrNull(WORKER_DISCOVERY_TIMEOUT_MILLIS) {
                fetchWorkerDiscoverCreatorIds(uid)
              }
            emit(ids ?: emptyList())
          }
        }
        .onStart { emit(emptyList()) }
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) {
            currentCoroutineContext().ensureActive()
          }
          emit(emptyList())
        }

    val followingIdsFlow =
      db.collection("users")
        .document(uid)
        .collection("following")
        .snapshots()
        .map { snap -> snap.documents.mapTo(mutableSetOf()) { it.id }.toSet() }
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) {
            currentCoroutineContext().ensureActive()
          }
          emit(emptySet())
        }

    val blockedIdsFlow =
      db.collection("users")
        .document(uid)
        .collection("blocked")
        .snapshots()
        .map { snap -> snap.documents.mapTo(mutableSetOf()) { it.id }.toSet() }
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) {
            currentCoroutineContext().ensureActive()
          }
          emit(emptySet())
        }

    emitAll(
      combine(discoverableCreatorsFlow, followingIdsFlow, blockedIdsFlow) { discoverableIds, followedIds, blockedIds ->
        val allEligible = LinkedHashSet<String>()
        allEligible.add(uid)
        followedIds
          .filter { it.isNotBlank() && it !in blockedIds }
          .forEach { allEligible.add(it) }
        discoverableIds
          .filter { it.isNotBlank() && it !in blockedIds }
          .forEach { allEligible.add(it) }

        cachedBlockedAuthors = blockedIds
        cachedEligibleAuthors = allEligible.toList()

        val initialWindow = LinkedHashSet<String>()
        initialWindow.add(uid)
        followedIds
          .filter { it.isNotBlank() && it !in blockedIds }
          .take(INITIAL_FOLLOWED_AUTHORS_LIMIT)
          .forEach { initialWindow.add(it) }
        discoverableIds
          .filter { it.isNotBlank() && it !in blockedIds }
          .forEach { authorId ->
            if (initialWindow.size < INITIAL_AUTHORS_WINDOW_LIMIT) {
              initialWindow.add(authorId)
            }
          }
        initialWindow.toList()
      }.flatMapLatest { authorIds ->
        if (authorIds.isEmpty()) {
          flowOf(emptyList())
        } else {
          val perAuthorFlows =
            authorIds.map { authorId ->
              val limitCount =
                if (authorId == uid) INITIAL_SELF_VIDEOS_LIMIT else INITIAL_PER_AUTHOR_VIDEOS_LIMIT
              val authorQuery =
                if (authorId == uid) {
                  db.collection("videos")
                    .whereEqualTo("authorId", authorId)
                    .limit(limitCount)
                } else {
                  db.collection("videos")
                    .whereEqualTo("authorId", authorId)
                    .whereEqualTo("visibility", "public")
                    .limit(limitCount)
                }
              authorQuery
                .snapshots()
                .map { snapshot ->
                  val lastDoc = snapshot.documents.lastOrNull()
                  if (lastDoc != null) {
                    authorPageCursors.putIfAbsent(authorId, lastDoc)
                  }
                  if (snapshot.documents.size.toLong() < limitCount) {
                    exhaustedAuthors.add(authorId)
                  }
                  snapshot
                    .toObjects(
                      VideoPost::class.java,
                      DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                    )
                    .let { posts ->
                      if (authorId == uid) posts.filter { it.visibility == PostVisibility.EVERYONE.wireValue } else posts
                    }
                }
                .catch { error ->
                  val firestoreError =
                    generateSequence(error) { it.cause }
                      .filterIsInstance<FirebaseFirestoreException>()
                      .firstOrNull()
                  if (firestoreError == null && error is CancellationException) {
                    currentCoroutineContext().ensureActive()
                  }
                  if (firestoreError?.code != FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                      handleFirestoreError(exceptionToLog, OperationType.LIST, "videos")
                    }
                  }
                  emit(emptyList())
                }
            }
          combine(perAuthorFlows) { creatorLists ->
            creatorLists
              .asSequence()
              .flatMap { it.asSequence() }
              .distinctBy { it.id }
              .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
              .take(INITIAL_FEED_CAP)
              .toList()
          }
        }
      }
    )
  }

  override suspend fun fetchNextPublicFeedPage(
    excludedVideoIds: Set<String>,
    pageSize: Int,
    rotationSeed: Long,
  ): List<VideoPost> {
    val uid = auth.currentUser?.uid ?: return emptyList()
    val safePageSize = pageSize.coerceIn(1, INITIAL_FEED_CAP)
    val blocked = cachedBlockedAuthors

    val poolAuthors =
      if (cachedEligibleAuthors.isNotEmpty()) {
        cachedEligibleAuthors
      } else {
        val discoverIds =
          withTimeoutOrNull(WORKER_DISCOVERY_TIMEOUT_MILLIS) {
            fetchWorkerDiscoverCreatorIds(uid)
          }.orEmpty()
        (listOf(uid) + discoverIds).distinct().also { cachedEligibleAuthors = it }
      }

    val eligible =
      poolAuthors
        .filter { it.isNotBlank() && it !in blocked && it !in exhaustedAuthors }
        .toMutableList()
    if (eligible.isEmpty()) return emptyList()

    val rng = kotlin.random.Random(rotationSeed)
    eligible.shuffle(rng)
    val selectedAuthors = eligible.take(PAGINATION_AUTHORS_PER_CALL)

    val fetched = coroutineScope {
      selectedAuthors.map { authorId ->
        async {
          runCatching {
            val baseQuery =
              if (authorId == uid) {
                db.collection("videos")
                  .whereEqualTo("authorId", authorId)
              } else {
                db.collection("videos")
                  .whereEqualTo("authorId", authorId)
                  .whereEqualTo("visibility", "public")
              }
            val cursor = authorPageCursors[authorId]
            val pagedQuery =
              if (cursor != null) {
                baseQuery.startAfter(cursor).limit(PAGINATION_PER_AUTHOR_LIMIT)
              } else {
                baseQuery.limit(PAGINATION_PER_AUTHOR_LIMIT)
              }
            val snap = pagedQuery.get().await()
            val lastDoc = snap.documents.lastOrNull()
            if (lastDoc != null) {
              authorPageCursors[authorId] = lastDoc
            }
            if (snap.documents.size.toLong() < PAGINATION_PER_AUTHOR_LIMIT) {
              exhaustedAuthors.add(authorId)
            }
            snap
              .toObjects(
                VideoPost::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
              )
              .let { posts ->
                if (authorId == uid) posts.filter { it.visibility == PostVisibility.EVERYONE.wireValue } else posts
              }
              .filter { it.id.isNotBlank() && it.id !in excludedVideoIds }
          }.getOrDefault(emptyList())
        }
      }.awaitAll().flatten()
    }

    return fetched
      .distinctBy { it.id }
      .shuffled(rng)
      .take(safePageSize)
  }

  override fun resetPublicFeedPagination() {
    authorPageCursors.clear()
    exhaustedAuthors.clear()
  }

  override fun observeUserVideos(userId: String): Flow<List<VideoPost>> = flow {
    val uid = requireUserId()
    val path = "videos"
    emitAll(
      db.collection("videos")
        .whereEqualTo("authorId", userId)
        .limit(50)
        .snapshots()
        .map { snapshot ->
          snapshot
            .toObjects(
              VideoPost::class.java,
              DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            )
            .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
        }
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) throw error
          val exceptionToLog = firestoreError ?: (error as? Exception)
          if (exceptionToLog != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, OperationType.LIST, path)
          }
          throw error
        }
    )
  }

  override fun observeUserPublicVideos(userId: String, limit: Long): Flow<List<VideoPost>> =
    observeUserVisibleVideos(userId = userId, includeFollowers = false, limit = limit)

  override fun observeUserVisibleVideos(
    userId: String,
    includeFollowers: Boolean,
    limit: Long,
  ): Flow<List<VideoPost>> = flow {
    val uid = currentUserIdProvider()
    require(userId.isNotBlank()) { "User ID must not be blank." }
    val safeLimit = limit.coerceIn(1L, 120L)
    val path = "videos"
    val baseQuery = db.collection("videos").whereEqualTo("authorId", userId)
    val effectiveIncludeFollowers = uid != null && includeFollowers
    val filteredQuery =
      if (effectiveIncludeFollowers) {
        baseQuery.whereIn("visibility", listOf("public", "followers"))
      } else {
        baseQuery.whereEqualTo("visibility", "public")
      }
    emitAll(
      filteredQuery
        .limit(safeLimit)
        .snapshots()
        .map { snapshot ->
          snapshot
            .toObjects(
              VideoPost::class.java,
              DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            )
            .let { posts ->
              if (uid == null) {
                posts.filter { !it.moderationHidden && it.visibility == PostVisibility.EVERYONE.wireValue }
              } else {
                posts
              }
            }
            .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
        }
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) throw error
          val exceptionToLog = firestoreError ?: (error as? Exception)
          if (exceptionToLog != null && uid != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, OperationType.LIST, path)
          }
          if (uid == null && firestoreError?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
            emit(emptyList())
          } else {
            throw error
          }
        }
    )
  }

  override suspend fun fetchFollowedUsersExclusivePosts(followedUserIds: Set<String>): List<VideoPost> {
    if (followedUserIds.isEmpty()) return emptyList()
    val uid = auth.currentUser?.uid ?: return emptyList()
    return coroutineScope {
      followedUserIds
        .filter { it.isNotBlank() && it != uid }
        .take(25)
        .map { authorId ->
          async {
            runCatching {
              db.collection("videos")
                .whereEqualTo("authorId", authorId)
                .whereEqualTo("visibility", "followers")
                .limit(10)
                .get()
                .await()
                .toObjects(
                  VideoPost::class.java,
                  DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                )
            }.getOrDefault(emptyList())
          }
        }
        .awaitAll()
        .flatten()
    }
  }

  override fun observeLikedVideoIds(userId: String): Flow<Set<String>> = flow {
    val uid = requireUserId()
    check(uid == userId) { "Cannot observe another user's liked videos." }
    val path = "users/$userId/liked_videos"
    emitAll(
      db.collection("users")
        .document(userId)
        .collection("liked_videos")
        .snapshots()
        .map { snapshot ->
          snapshot.documents.mapTo(mutableSetOf()) { doc ->
            doc.getString("videoId")?.takeIf { it.isNotBlank() } ?: doc.id
          }
        }
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) throw error
          val exceptionToLog = firestoreError ?: (error as? Exception)
          if (exceptionToLog != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, OperationType.LIST, path)
          }
          throw error
        }
    )
  }

  private data class LikeTransactionOutcome(
    val isLiked: Boolean,
    val authorId: String,
    val changed: Boolean,
    val notificationId: String? = null,
  )

  override suspend fun toggleVideoLike(
    userId: String,
    videoId: String,
    expectedCurrentlyLiked: Boolean?,
    actorUsername: String?,
  ): Result<Boolean> {
    val path = "videos/$videoId/likes/$userId"
    return try {
      val uid = requireUserId()
      check(uid == userId) { "Authenticated user mismatch while updating like." }
      require(videoId.length in 1..128 && VALID_ID_REGEX.matches(videoId)) {
        "Invalid video ID."
      }

      val videoRef = db.collection("videos").document(videoId)
      val videoLikeRef = videoRef.collection("likes").document(uid)
      val userLikedRef = db.collection("users").document(uid).collection("liked_videos").document(videoId)
      val providedUsername =
        actorUsername
          ?.trim()
          ?.lowercase()
          ?.takeIf { it.length in 3..30 && USERNAME_REGEX.matches(it) }
      val selfProfileRef = db.collection("users_public").document(uid)

      val outcome =
        db.runTransaction { tx ->
          // Firestore transactions require all reads before any writes.
          val videoSnap = tx.get(videoRef)
          val videoLikeSnap = tx.get(videoLikeRef)
          val userLikedSnap = tx.get(userLikedRef)
          val selfProfileSnap = if (providedUsername == null) tx.get(selfProfileRef) else null

          check(videoSnap.exists()) { "Video post was not found." }
          val authorId = videoSnap.getString("authorId").orEmpty()
          val currentLikes = (videoSnap.getLong("likesCount") ?: 0L).coerceAtLeast(0L)
          val currentlyLiked = videoLikeSnap.exists()
          val desiredLiked = expectedCurrentlyLiked?.let { !it } ?: !currentlyLiked

          if (desiredLiked == currentlyLiked) {
            if (desiredLiked && !userLikedSnap.exists()) {
              tx.set(
                userLikedRef,
                mapOf(
                  "videoId" to videoId,
                  "userId" to uid,
                  "createdAt" to FieldValue.serverTimestamp(),
                ),
              )
            } else if (!desiredLiked && userLikedSnap.exists()) {
              tx.delete(userLikedRef)
            }
            return@runTransaction LikeTransactionOutcome(
              isLiked = desiredLiked,
              authorId = authorId,
              changed = false,
            )
          }

          var createdNotifId: String? = null
          if (desiredLiked) {
            val likePayload =
              mapOf(
                "videoId" to videoId,
                "userId" to uid,
                "createdAt" to FieldValue.serverTimestamp(),
              )
            tx.set(videoLikeRef, likePayload)
            tx.set(userLikedRef, likePayload)
            tx.update(
              videoRef,
              mapOf(
                "likesCount" to (currentLikes + 1L),
                "updatedAt" to FieldValue.serverTimestamp(),
              ),
            )

            if (authorId.isNotBlank() && authorId != uid) {
              val resolvedUsername =
                providedUsername
                  ?: selfProfileSnap
                    ?.getString("username")
                    ?.takeIf { it.length in 3..30 && USERNAME_REGEX.matches(it) }
                  ?: UserRepository.deriveValidUsername(auth.currentUser?.displayName, uid)
              val notifRef =
                db.collection("users")
                  .document(authorId)
                  .collection("notifications")
                  .document()
              tx.set(
                notifRef,
                mapOf(
                  "recipientId" to authorId,
                  "actorId" to uid,
                  "actorUsername" to resolvedUsername,
                  "type" to "like",
                  "targetVideoId" to videoId,
                  "message" to "@$resolvedUsername liked your video",
                  "read" to false,
                  "createdAt" to FieldValue.serverTimestamp(),
                ),
              )
              createdNotifId = notifRef.id
            }
          } else {
            check(currentLikes > 0L) { "Cannot decrement likes count below zero." }
            tx.delete(videoLikeRef)
            if (userLikedSnap.exists()) {
              tx.delete(userLikedRef)
            }
            tx.update(
              videoRef,
              mapOf(
                "likesCount" to (currentLikes - 1L),
                "updatedAt" to FieldValue.serverTimestamp(),
              ),
            )
          }

          LikeTransactionOutcome(
            isLiked = desiredLiked,
            authorId = authorId,
            changed = true,
            notificationId = createdNotifId,
          )
        }.await()

      if (outcome.changed && outcome.isLiked && outcome.notificationId != null && outcome.authorId.isNotBlank()) {
        pushDispatchScheduler.schedule(
          PushNotificationDispatchRequest(
            notificationId = outcome.notificationId,
            type = "like",
            recipientId = outcome.authorId,
            targetVideoId = videoId,
          )
        )
      }

      Result.success(outcome.isLiked)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, path)
      Result.failure(e)
    }
  }

  override fun observeVideoComments(videoId: String): Flow<List<VideoComment>> = flow {
    val uid = requireUserId()
    require(videoId.length in 1..128 && VALID_ID_REGEX.matches(videoId)) {
      "Invalid video ID."
    }
    val path = "videos/$videoId/comments"
    emitAll(
      db.collection("videos")
        .document(videoId)
        .collection("comments")
        .orderBy("createdAt", Query.Direction.DESCENDING)
        .limit(100)
        .snapshots()
        .map { snapshot ->
          snapshot
            .toObjects(
              VideoComment::class.java,
              DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            )
            .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
        }
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) throw error
          val exceptionToLog = firestoreError ?: (error as? Exception)
          if (exceptionToLog != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, OperationType.LIST, path)
          }
          throw error
        }
    )
  }

  override suspend fun addComment(
    userId: String,
    videoId: String,
    text: String,
  ): Result<VideoComment> =
    addCommentReply(userId = userId, videoId = videoId, text = text, parentComment = null)

  override suspend fun addCommentReply(
    userId: String,
    videoId: String,
    text: String,
    parentComment: VideoComment?,
  ): Result<VideoComment> {
    val commentId = "cmt_${UUID.randomUUID().toString().replace("-", "").take(24)}"
    val path = "videos/$videoId/comments/$commentId"
    return try {
      val uid = requireUserId()
      check(uid == userId) { "Authenticated user mismatch while posting comment." }
      require(videoId.length in 1..128 && VALID_ID_REGEX.matches(videoId)) {
        "Invalid video ID."
      }
      val cleanText = text.trim()
      require(cleanText.isNotEmpty()) { "Comment cannot be empty." }
      require(cleanText.length <= MAX_COMMENT_LENGTH) {
        "Comment must be $MAX_COMMENT_LENGTH characters or fewer."
      }

      val profileSnap = db.collection("users_public").document(uid).get().await()
      val authorUsername =
        profileSnap
          .getString("username")
          ?.trim()
          ?.lowercase()
          ?.takeIf { it.length in 3..30 && USERNAME_REGEX.matches(it) }
          ?: UserRepository.deriveValidUsername(auth.currentUser?.displayName, uid)
      val authorDisplayName =
        profileSnap
          .getString("displayName")
          ?.trim()
          ?.takeIf { it.isNotEmpty() }
          ?.take(50)
          ?: auth.currentUser?.displayName?.trim()?.takeIf { it.isNotEmpty() }?.take(50)
          ?: authorUsername
      val authorAvatarUrl =
        (profileSnap.getString("avatarUrl") ?: auth.currentUser?.photoUrl?.toString())
          ?.trim()
          ?.takeIf { it.isNotEmpty() && it.length <= 500 }

      val validParentId = parentComment?.id?.trim()?.takeIf { VALID_ID_REGEX.matches(it) }
      val validReplyToUserId =
        parentComment?.authorId?.trim()?.takeIf {
          validParentId != null && VALID_ID_REGEX.matches(it) && it != uid
        }
      val validReplyToUsername =
        parentComment?.authorUsername
          ?.trim()
          ?.lowercase()
          ?.takeIf { validReplyToUserId != null && it.length in 3..30 && USERNAME_REGEX.matches(it) }

      val videoRef = db.collection("videos").document(videoId)
      val commentRef = videoRef.collection("comments").document(commentId)
      val videoPreSnap = videoRef.get().await()
      check(videoPreSnap.exists()) { "Video post was not found." }
      val preAuthorId = videoPreSnap.getString("authorId").orEmpty()
      val preVisibility = videoPreSnap.getString("visibility").orEmpty()
      val preAuthorPrivate =
        if (preAuthorId.isNotBlank() && preAuthorId != uid) {
          runCatching {
            db.collection("users_public").document(preAuthorId).get().await().getBoolean("privateAccount") == true
          }.getOrDefault(false)
        } else {
          false
        }

      suspend fun canRecipientViewVideoPreCheck(targetId: String): Boolean {
        if (targetId.isBlank() || preAuthorId.isBlank()) return false
        if (targetId == preAuthorId) return true
        if (preVisibility == PostVisibility.ONLY_ME.wireValue) return false
        val profileAccessible =
          runCatching {
            db.collection("users_public").document(targetId).get().await().exists()
          }.getOrDefault(false)
        if (!profileAccessible) return false
        if (preVisibility == PostVisibility.FOLLOWERS.wireValue || preAuthorPrivate) {
          return runCatching {
            db.collection("users")
              .document(preAuthorId)
              .collection("followers")
              .document(targetId)
              .get()
              .await()
              .exists()
          }.getOrDefault(false)
        }
        return true
      }

      val includeReplyNotification =
        validReplyToUserId != null &&
          validReplyToUserId != preAuthorId &&
          canRecipientViewVideoPreCheck(validReplyToUserId)

      // Firestore limits a transaction's security rule evaluation to 20 unique document reads:
      // third-party reply + 1 mention = ~18 reads; no third-party reply + 2 mentions = ~18 reads.
      val maxMentionsAllowed = if (includeReplyNotification) 1 else 2

      val mentionUsernames = extractMentionUsernames(cleanText, authorUsername, validReplyToUsername)

      val mentionTargets =
        buildList {
          val seenIds = mutableSetOf<String>()
          for (handle in mentionUsernames) {
            if (size >= maxMentionsAllowed) break
            val targetId = resolveDiscoverableMentionUserId(handle) ?: continue
            if (targetId == uid ||
              targetId == validReplyToUserId ||
              targetId == preAuthorId ||
              targetId in seenIds
            ) {
              continue
            }
            if (canRecipientViewVideoPreCheck(targetId)) {
              seenIds.add(targetId)
              add(targetId to handle)
            }
          }
        }

      suspend fun runCommentTransaction(
        withReplyNotification: Boolean,
        verifiedMentions: List<Pair<String, String>>,
      ): List<PushNotificationDispatchRequest> {
        val mentionIds = verifiedMentions.map { it.first }
        return db.runTransaction { tx ->
          // Firestore transactions require all reads before any writes.
          val videoSnap = tx.get(videoRef)
          check(videoSnap.exists()) { "Video post was not found." }
          val authorId = videoSnap.getString("authorId").orEmpty()
          val currentComments = (videoSnap.getLong("commentsCount") ?: 0L).coerceAtLeast(0L)

          val commentPayload =
            mapOf(
              "videoId" to videoId,
              "authorId" to uid,
              "authorUsername" to authorUsername,
              "authorDisplayName" to authorDisplayName,
              "authorAvatarUrl" to authorAvatarUrl,
              "parentCommentId" to validParentId,
              "replyToUserId" to validReplyToUserId,
              "replyToUsername" to validReplyToUsername,
              "mentionedUserIds" to mentionIds.takeIf { it.isNotEmpty() },
              "text" to cleanText,
              "createdAt" to FieldValue.serverTimestamp(),
            ).filterValues { it != null }

          tx.set(commentRef, commentPayload)
          tx.update(
            videoRef,
            mapOf(
              "commentsCount" to (currentComments + 1L),
              "lastCommentId" to commentId,
              "updatedAt" to FieldValue.serverTimestamp(),
            ),
          )

          val dispatches = mutableListOf<PushNotificationDispatchRequest>()

          if (authorId.isNotBlank() && authorId != uid) {
            val notifRef =
              db.collection("users")
                .document(authorId)
                .collection("notifications")
                .document()
            tx.set(
              notifRef,
              mapOf(
                "recipientId" to authorId,
                "actorId" to uid,
                "actorUsername" to authorUsername,
                "type" to "comment",
                "targetVideoId" to videoId,
                "targetCommentId" to commentId,
                "message" to "@$authorUsername commented: ${cleanText.take(80)}".take(240),
                "read" to false,
                "createdAt" to FieldValue.serverTimestamp(),
              ),
            )
            dispatches.add(
              PushNotificationDispatchRequest(
                notificationId = notifRef.id,
                type = "comment",
                recipientId = authorId,
                targetVideoId = videoId,
                targetCommentId = commentId,
              )
            )
          }

          if (withReplyNotification && validReplyToUserId != null && validReplyToUserId != authorId) {
            val replyNotifRef =
              db.collection("users")
                .document(validReplyToUserId)
                .collection("notifications")
                .document()
            tx.set(
              replyNotifRef,
              mapOf(
                "recipientId" to validReplyToUserId,
                "actorId" to uid,
                "actorUsername" to authorUsername,
                "type" to "reply",
                "targetVideoId" to videoId,
                "targetCommentId" to commentId,
                "message" to "@$authorUsername replied: ${cleanText.take(80)}".take(240),
                "read" to false,
                "createdAt" to FieldValue.serverTimestamp(),
              ),
            )
            dispatches.add(
              PushNotificationDispatchRequest(
                notificationId = replyNotifRef.id,
                type = "reply",
                recipientId = validReplyToUserId,
                targetVideoId = videoId,
                targetCommentId = commentId,
              )
            )
          }

          if (authorId == preAuthorId) {
            val mentionNotifId = "mention_$commentId"
            verifiedMentions
              .filter { (targetId, _) -> targetId != authorId }
              .forEach { (targetId, _) ->
                val mentionNotifRef =
                  db.collection("users")
                    .document(targetId)
                    .collection("notifications")
                    .document(mentionNotifId)
                tx.set(
                  mentionNotifRef,
                  mapOf(
                    "recipientId" to targetId,
                    "actorId" to uid,
                    "actorUsername" to authorUsername,
                    "type" to "mention",
                    "targetVideoId" to videoId,
                    "targetCommentId" to commentId,
                    "message" to "@$authorUsername mentioned you: ${cleanText.take(80)}".take(240),
                    "read" to false,
                    "createdAt" to FieldValue.serverTimestamp(),
                  ),
                )
                dispatches.add(
                  PushNotificationDispatchRequest(
                    notificationId = mentionNotifId,
                    type = "mention",
                    recipientId = targetId,
                    targetVideoId = videoId,
                    targetCommentId = commentId,
                  )
                )
              }
          }

          dispatches
        }.await()
      }

      var persistedMentionIds = mentionTargets.map { it.first }
      val scheduledDispatches =
        try {
          runCommentTransaction(
            withReplyNotification = includeReplyNotification,
            verifiedMentions = mentionTargets,
          )
        } catch (err: FirebaseFirestoreException) {
          if (err.code == FirebaseFirestoreException.Code.PERMISSION_DENIED &&
            (includeReplyNotification || mentionTargets.isNotEmpty())
          ) {
            // If an author-side block made an optional reply/mention recipient ineligible, preserve the comment itself.
            persistedMentionIds = emptyList()
            runCommentTransaction(
              withReplyNotification = false,
              verifiedMentions = emptyList(),
            )
          } else {
            throw err
          }
        }

      scheduledDispatches.forEach { dispatchRequest ->
        pushDispatchScheduler.schedule(dispatchRequest)
      }

      Result.success(
        VideoComment(
          id = commentId,
          videoId = videoId,
          authorId = uid,
          authorUsername = authorUsername,
          authorDisplayName = authorDisplayName,
          authorAvatarUrl = authorAvatarUrl,
          parentCommentId = validParentId,
          replyToUserId = validReplyToUserId,
          replyToUsername = validReplyToUsername,
          mentionedUserIds = persistedMentionIds,
          text = cleanText,
          createdAt = Timestamp.now(),
        )
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, path)
      Result.failure(e)
    }
  }

  override suspend fun deleteComment(
    userId: String,
    videoId: String,
    commentId: String,
  ): Result<Unit> {
    val path = "videos/$videoId/comments/$commentId"
    return try {
      val uid = requireUserId()
      check(uid == userId) { "Authenticated user mismatch while deleting comment." }
      require(videoId.length in 1..128 && VALID_ID_REGEX.matches(videoId)) {
        "Invalid video ID."
      }
      require(commentId.length in 1..128 && VALID_ID_REGEX.matches(commentId)) {
        "Invalid comment ID."
      }

      val videoRef = db.collection("videos").document(videoId)
      val commentRef = videoRef.collection("comments").document(commentId)

      db.runTransaction { tx ->
        // Firestore transactions require all reads before any writes.
        val videoSnap = tx.get(videoRef)
        val commentSnap = tx.get(commentRef)

        check(videoSnap.exists()) { "Video post was not found." }
        check(commentSnap.exists()) { "Comment was not found." }
        check(commentSnap.getString("authorId") == uid) {
          "You can only delete your own comments."
        }
        val currentComments = (videoSnap.getLong("commentsCount") ?: 0L).coerceAtLeast(0L)
        check(currentComments > 0L) { "Cannot decrement comments count below zero." }

        tx.delete(commentRef)
        tx.update(
          videoRef,
          mapOf(
            "commentsCount" to (currentComments - 1L),
            "lastCommentId" to commentId,
            "updatedAt" to FieldValue.serverTimestamp(),
          ),
        )
      }.await()

      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.DELETE, path)
      Result.failure(e)
    }
  }

  override fun observeSavedVideoIds(userId: String): Flow<List<String>> = flow {
    val uid = requireUserId()
    check(uid == userId) { "Cannot observe another user's saved videos." }
    val path = "users/$userId/saved_videos"
    emitAll(
      db.collection("users")
        .document(userId)
        .collection("saved_videos")
        .snapshots()
        .map { snapshot ->
          snapshot.documents
            .sortedByDescending { doc ->
              doc.getTimestamp(
                "createdAt",
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
              ) ?: Timestamp(0, 0)
            }
            .map { doc ->
              doc.getString("videoId")?.takeIf { it.isNotBlank() } ?: doc.id
            }
            .distinct()
        }
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) throw error
          val exceptionToLog = firestoreError ?: (error as? Exception)
          if (exceptionToLog != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, OperationType.LIST, path)
          }
          throw error
        }
    )
  }

  override suspend fun toggleVideoSave(
    userId: String,
    videoId: String,
    expectedCurrentlySaved: Boolean?,
  ): Result<Boolean> {
    val path = "users/$userId/saved_videos/$videoId"
    return try {
      val uid = requireUserId()
      check(uid == userId) { "Authenticated user mismatch while updating saved videos." }
      require(videoId.length in 1..128 && VALID_ID_REGEX.matches(videoId)) {
        "Invalid video ID."
      }

      val savedRef = db.collection("users").document(uid).collection("saved_videos").document(videoId)
      val videoRef = db.collection("videos").document(videoId)

      val nowSaved =
        db.runTransaction { tx ->
          // Firestore transactions require all reads before any writes.
          val savedSnap = tx.get(savedRef)
          val videoSnap = tx.get(videoRef)

          val currentlySaved = savedSnap.exists()
          val desiredSaved = expectedCurrentlySaved?.let { !it } ?: !currentlySaved

          if (desiredSaved == currentlySaved) {
            return@runTransaction desiredSaved
          }

          if (desiredSaved) {
            check(videoSnap.exists()) { "Video post was not found." }
            tx.set(
              savedRef,
              mapOf(
                "videoId" to videoId,
                "userId" to uid,
                "createdAt" to FieldValue.serverTimestamp(),
              ),
            )
          } else {
            tx.delete(savedRef)
          }
          desiredSaved
        }.await()

      Result.success(nowSaved)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, path)
      Result.failure(e)
    }
  }

  override fun observeRepostedVideoIds(userId: String): Flow<List<String>> = flow {
    if (userId.isBlank() || !VALID_ID_REGEX.matches(userId)) {
      emit(emptyList())
      return@flow
    }
    val uid = auth.currentUser?.uid
    val path = "users/$userId/reposts"
    emitAll(
      db.collection("users")
        .document(userId)
        .collection("reposts")
        .snapshots()
        .map { snapshot ->
          snapshot.documents
            .sortedByDescending { doc ->
              doc.getTimestamp(
                "createdAt",
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
              ) ?: Timestamp(0, 0)
            }
            .map { doc ->
              doc.getString("videoId")?.takeIf { it.isNotBlank() } ?: doc.id
            }
            .distinct()
        }
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) {
            currentCoroutineContext().ensureActive()
          }
          if (firestoreError?.code != FirebaseFirestoreException.Code.PERMISSION_DENIED) {
            val exceptionToLog = firestoreError ?: (error as? Exception)
            if (exceptionToLog != null && uid != null && auth.currentUser?.uid == uid) {
              handleFirestoreError(exceptionToLog, OperationType.LIST, path)
            }
          }
          emit(emptyList())
        }
    )
  }

  override suspend fun toggleVideoRepost(
    userId: String,
    video: VideoPost,
    expectedCurrentlyReposted: Boolean?,
  ): Result<Boolean> {
    val videoId = video.id
    val path = "users/$userId/reposts/$videoId"
    return try {
      val uid = requireUserId()
      check(uid == userId) { "Authenticated user mismatch while updating reposts." }
      require(videoId.length in 1..128 && VALID_ID_REGEX.matches(videoId)) {
        "Invalid video ID."
      }
      val repostRef = db.collection("users").document(uid).collection("reposts").document(videoId)
      val videoRef = db.collection("videos").document(videoId)

      val nowReposted =
        db.runTransaction { tx ->
          val repostSnap = tx.get(repostRef)
          val videoSnap = tx.get(videoRef)
          val currentlyReposted = repostSnap.exists()
          val desiredReposted = expectedCurrentlyReposted?.let { !it } ?: !currentlyReposted
          if (desiredReposted == currentlyReposted) {
            return@runTransaction desiredReposted
          }
          if (desiredReposted) {
            check(videoSnap.exists()) { "Video post was not found." }
            val authorId =
              videoSnap.getString("authorId")?.takeIf { it.isNotBlank() } ?: video.authorId
            check(authorId.isNotBlank()) { "Video author information is missing." }
            tx.set(
              repostRef,
              mapOf(
                "videoId" to videoId,
                "userId" to uid,
                "authorId" to authorId,
                "createdAt" to FieldValue.serverTimestamp(),
              ),
            )
          } else {
            tx.delete(repostRef)
          }
          desiredReposted
        }.await()

      Result.success(nowReposted)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, path)
      Result.failure(e)
    }
  }

  override fun observeActiveStories(
    viewerUserId: String?,
    followedUserIds: Set<String>,
  ): Flow<List<StoryPost>> = flow {
    val uid = auth.currentUser?.uid
    val discoverAuthorsFlow: Flow<List<String>> =
      if (uid == null || viewerUserId.isNullOrBlank()) {
        db.collection("users_public")
          .whereEqualTo("discoverable", true)
          .whereEqualTo("privateAccount", false)
          .limit(12L)
          .snapshots()
          .map { snap ->
            snap.documents.mapNotNull { doc ->
              doc.getString("userId")?.takeIf { it.isNotBlank() } ?: doc.id
            }.distinct()
          }
          .catch { error ->
            val firestoreError =
              generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) {
              currentCoroutineContext().ensureActive()
            }
            emit(emptyList())
          }
      } else {
        flow {
          val workerIds =
            withTimeoutOrNull(WORKER_DISCOVERY_TIMEOUT_MILLIS) {
              fetchWorkerDiscoverCreatorIds(uid)
            }.orEmpty()
          emit((listOf(uid) + followedUserIds + workerIds).filter { it.isNotBlank() }.distinct().take(18))
        }.catch { error ->
          if (error is CancellationException) throw error
          emit((listOfNotNull(uid) + followedUserIds).distinct())
        }
      }

    emitAll(
      discoverAuthorsFlow.flatMapLatest { authorIds ->
        if (authorIds.isEmpty()) {
          flowOf(emptyList())
        } else {
          val nowThreshold = Timestamp(Date(System.currentTimeMillis() + 5_000L))
          val perAuthorFlows =
            authorIds.map { authorId ->
              val storyQuery =
                if (uid != null && authorId == uid) {
                  db.collection("users")
                    .document(authorId)
                    .collection("stories")
                    .limit(10L)
                } else {
                  db.collection("users")
                    .document(authorId)
                    .collection("stories")
                    .whereGreaterThan("expiresAt", nowThreshold)
                    .limit(8L)
                }
              storyQuery
                .snapshots()
                .map { snapshot ->
                  val nowMillis = System.currentTimeMillis()
                  snapshot
                    .toObjects(
                      StoryPost::class.java,
                      DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                    )
                    .filter { story ->
                      val expMillis = story.expiresAt?.toDate()?.time ?: 0L
                      !story.moderationHidden && expMillis > nowMillis
                    }
                }
                .catch { error ->
                  val firestoreError =
                    generateSequence(error) { it.cause }
                      .filterIsInstance<FirebaseFirestoreException>()
                      .firstOrNull()
                  if (firestoreError == null && error is CancellationException) {
                    currentCoroutineContext().ensureActive()
                  }
                  emit(emptyList())
                }
            }
          combine(perAuthorFlows) { lists ->
            lists
              .asSequence()
              .flatMap { it.asSequence() }
              .distinctBy { it.id }
              .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
              .take(24)
              .toList()
          }
        }
      }
    )
  }

  override suspend fun publishVideoStory(
    userId: String,
    video: VideoPost,
    caption: String,
  ): Result<String> {
    val storyId = "st_${UUID.randomUUID().toString().replace("-", "").take(24)}"
    val path = "users/$userId/stories/$storyId"
    return try {
      val uid = requireUserId()
      check(uid == userId) { "Authenticated user mismatch while creating story." }
      if (video.visibility == PostVisibility.ONLY_ME.wireValue && video.authorId != uid) {
        return Result.failure(IllegalStateException("Private videos cannot be shared to your Story."))
      }
      val profileSnap = db.collection("users_public").document(uid).get().await()
      check(profileSnap.exists()) { "Creator profile is not initialized yet." }
      val username =
        profileSnap.getString("username")?.takeIf { it.length in 3..30 }
          ?: UserRepository.deriveValidUsername(auth.currentUser?.displayName, uid)
      val isPrivateAccount = profileSnap.getBoolean("privateAccount") == true
      val storyVisibility =
        if (isPrivateAccount) PostVisibility.FOLLOWERS.wireValue else PostVisibility.EVERYONE.wireValue
      val cleanCaption = caption.trim().take(200)
      val cleanDeliveryType = if (video.deliveryType == "authenticated") "authenticated" else "upload"
      val nowMs = System.currentTimeMillis()
      val expiresAt = Timestamp(Date(nowMs + 24L * 60L * 60L * 1000L))

      val payload =
        buildMap<String, Any> {
          put("authorId", uid)
          put("authorUsername", username)
          if (video.id.isNotBlank() && VALID_ID_REGEX.matches(video.id)) {
            put("sourceVideoId", video.id)
          }
          put("caption", cleanCaption)
          put("visibility", storyVisibility)
          put("deliveryType", cleanDeliveryType)
          video.storagePath?.trim()?.takeIf { it.isNotEmpty() && it.length <= 500 }?.let {
            put("storagePath", it)
          }
          if (cleanDeliveryType != "authenticated") {
            video.playbackUrl?.trim()?.takeIf { it.isNotEmpty() && it.length <= 500 }?.let {
              put("playbackUrl", it)
            }
          }
          put("createdAt", FieldValue.serverTimestamp())
          put("expiresAt", expiresAt)
        }

      db.collection("users")
        .document(uid)
        .collection("stories")
        .document(storyId)
        .set(payload)
        .await()
      Result.success(storyId)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, path)
      Result.failure(e)
    }
  }

  override suspend fun getVideoById(videoId: String): Result<VideoPost?> {
    val path = "videos/$videoId"
    return try {
      requireUserId()
      require(videoId.length in 1..128 && VALID_ID_REGEX.matches(videoId)) {
        "Invalid video ID."
      }
      val snap = db.collection("videos").document(videoId).get().await()
      val post =
        if (snap.exists()) {
          snap.toObject(
            VideoPost::class.java,
            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
          )
        } else {
          null
        }
      Result.success(post)
    } catch (e: CancellationException) {
      throw e
    } catch (e: FirebaseFirestoreException) {
      if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
        e.code == FirebaseFirestoreException.Code.NOT_FOUND
      ) {
        Result.success(null)
      } else {
        handleFirestoreError(e, OperationType.GET, path)
        Result.failure(e)
      }
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.GET, path)
      Result.failure(e)
    }
  }

  override suspend fun updateVideoPost(
    userId: String,
    videoId: String,
    caption: String,
    visibility: String,
  ): Result<Unit> {
    val path = "videos/$videoId"
    return try {
      val uid = requireUserId()
      check(uid == userId) { "You can only edit your own posts." }
      require(videoId.length in 1..128 && VALID_ID_REGEX.matches(videoId)) {
        "Invalid video ID."
      }
      val cleanCaption = caption.trim()
      val cleanVisibility = PostVisibility.fromWire(visibility.trim().lowercase()).wireValue
      require(cleanCaption.length <= 300) {
        "Caption and hashtags must be 300 characters or fewer."
      }

      val videoRef = db.collection("videos").document(videoId)
      db.runTransaction { tx ->
        val snap = tx.get(videoRef)
        check(snap.exists()) { "Post was not found." }
        check(snap.getString("authorId") == uid) { "You can only edit your own posts." }
        tx.update(
          videoRef,
          mapOf(
            "caption" to cleanCaption,
            "visibility" to cleanVisibility,
            "updatedAt" to FieldValue.serverTimestamp(),
          ),
        )
      }.await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, path)
      Result.failure(e)
    }
  }

  override suspend fun deleteVideoPostWithCleanup(
    userId: String,
    videoId: String,
    workerBaseUrl: String,
  ): Result<Unit> {
    val path = "videos/$videoId"
    return try {
      val uid = requireUserId()
      check(uid == userId) { "Cannot delete another creator's video." }
      require(videoId.length in 1..128 && VALID_ID_REGEX.matches(videoId)) {
        "Invalid video ID."
      }

      val videoRef = db.collection("videos").document(videoId)
      val videoSnap = videoRef.get().await()
      check(videoSnap.exists()) { "Post was not found." }
      check(videoSnap.getString("authorId") == uid) { "Cannot delete another creator's video." }

      val storagePath = videoSnap.getString("storagePath")?.trim().orEmpty()
      if (storagePath.isNotBlank()) {
        runCatching {
          val idToken = auth.currentUser?.getIdToken(false)?.await()?.token?.trim().orEmpty()
          val installationId = runCatching { installationIdProvider() }.getOrNull()
          if (idToken.isNotBlank()) {
            mediaStorageService.deleteRemoteVideoMedia(
              workerBaseUrl = workerBaseUrl,
              firebaseIdToken = idToken,
              videoId = videoId,
              publicId = storagePath,
              installationId = installationId,
            )
          }
        }
      }

      val likesDocs = videoRef.collection("likes").limit(200).get().await().documents
      val commentsDocs = videoRef.collection("comments").limit(250).get().await().documents
      val profileRef = db.collection("users_public").document(uid)
      val userLikedRef = db.collection("users").document(uid).collection("liked_videos").document(videoId)
      val userSavedRef = db.collection("users").document(uid).collection("saved_videos").document(videoId)

      db.runTransaction { tx ->
        val profileSnap = tx.get(profileRef)
        val userLikedSnap = tx.get(userLikedRef)
        val userSavedSnap = tx.get(userSavedRef)

        likesDocs.forEach { doc -> tx.delete(doc.reference) }
        commentsDocs.forEach { doc -> tx.delete(doc.reference) }
        if (userLikedSnap.exists()) tx.delete(userLikedRef)
        if (userSavedSnap.exists()) tx.delete(userSavedRef)
        tx.delete(videoRef)

        if (profileSnap.exists()) {
          val currentCount = (profileSnap.getLong("videosCount") ?: 0L).coerceAtLeast(0L)
          if (currentCount > 0L) {
            tx.update(
              profileRef,
              mapOf(
                "videosCount" to (currentCount - 1L),
                "updatedAt" to FieldValue.serverTimestamp(),
              ),
            )
          }
        }
      }.await()

      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.DELETE, path)
      Result.failure(e)
    }
  }

  override suspend fun resolveVideoPlaybackMedia(
    video: VideoPost,
    purpose: String,
  ): Result<com.vynoza.app.data.service.ProtectedPlaybackMedia> {
    val uid = currentUserIdProvider()?.trim().orEmpty()
    val cleanPurpose = if (purpose == "download") "download" else "playback"
    val directUrl = video.playbackUrl?.trim()?.takeIf { it.isNotBlank() }

    // Preserve fast zero-hop playback for legacy public "upload" videos and public links.
    if (cleanPurpose == "playback" && directUrl != null && video.deliveryType != "authenticated") {
      return Result.success(
        com.vynoza.app.data.service.ProtectedPlaybackMedia(
          playbackUrl = directUrl,
          thumbnailUrl = null,
          deliveryType = video.deliveryType,
          downloadAllowed = true,
        )
      )
    }

    // Creators can always download their own legacy upload videos.
    if (cleanPurpose == "download" &&
      uid.isNotBlank() &&
      video.authorId == uid &&
      directUrl != null &&
      video.deliveryType != "authenticated"
    ) {
      return Result.success(
        com.vynoza.app.data.service.ProtectedPlaybackMedia(
          playbackUrl = directUrl,
          thumbnailUrl = null,
          deliveryType = video.deliveryType,
          downloadAllowed = true,
        )
      )
    }

    val configuredWorkerUrl = PushDispatchClient.resolveConfiguredWorkerUrl(workerBaseUrl)
    if (cleanPurpose == "download" &&
      video.deliveryType != "authenticated" &&
      (uid.isBlank() || configuredWorkerUrl == null)
    ) {
      val creatorAllows = fetchAuthorAllowVideoDownloads(video.authorId)
      if (!creatorAllows) {
        return Result.failure(IllegalStateException("Downloads are disabled by this creator."))
      }
      return if (directUrl != null) {
        Result.success(
          com.vynoza.app.data.service.ProtectedPlaybackMedia(
            playbackUrl = directUrl,
            thumbnailUrl = null,
            deliveryType = video.deliveryType,
            downloadAllowed = true,
          )
        )
      } else {
        Result.failure(IllegalStateException("Video playback URL unavailable."))
      }
    }

    if (uid.isBlank() || video.id.isBlank()) {
      return Result.failure(IllegalStateException("Video playback URL unavailable."))
    }

    val cacheKey = "$uid:${video.id}:${video.deliveryType}:$cleanPurpose"
    if (cleanPurpose == "playback") {
      playbackMediaCache[cacheKey]?.let { return Result.success(it) }
    }

    return try {
      val idToken = idTokenProvider()?.trim().orEmpty()
      val installationId = runCatching { installationIdProvider() }.getOrNull()
      val result =
        mediaStorageService.resolveProtectedPlaybackMedia(
          workerBaseUrl = configuredWorkerUrl ?: workerBaseUrl,
          firebaseIdToken = idToken,
          videoId = video.id,
          installationId = installationId,
          purpose = cleanPurpose,
        )
      result.onSuccess { media ->
        if (cleanPurpose == "playback") {
          playbackMediaCache[cacheKey] = media
        }
      }
      result
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  private suspend fun fetchAuthorAllowVideoDownloads(authorId: String): Boolean {
    val cleanAuthorId = authorId.trim()
    if (cleanAuthorId.isEmpty()) return true
    return try {
      val snap = db.collection("users_public").document(cleanAuthorId).get().await()
      snap.getBoolean("allowVideoDownloads") ?: true
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      true
    }
  }

  internal suspend fun resolveDiscoverableMentionUserId(
    handle: String,
    workerBaseUrl: String = this.workerBaseUrl,
    idTokenOverride: String? = null,
  ): String? {
    val clean = handle.trim().removePrefix("@").lowercase()
    if (clean.length !in 3..30 || !USERNAME_REGEX.matches(clean)) return null
    val workerUrl = PushDispatchClient.resolveConfiguredWorkerUrl(workerBaseUrl) ?: return null
    val idToken =
      idTokenOverride?.trim()
        ?: try {
          idTokenProvider()?.trim().orEmpty()
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          ""
        }
    val installationId =
      try {
        installationIdProvider()?.trim()?.takeIf { it.isNotBlank() }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        null
      }
    if (idToken.isBlank() || installationId == null) return null
    val rawBody =
      kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        pushDispatchClient.lookupDiscoverableUsername(
          workerBaseUrl = workerUrl,
          firebaseIdToken = idToken,
          username = clean,
          installationId = installationId,
        )
      } ?: return null
    val creator = runCatching { org.json.JSONObject(rawBody).optJSONObject("creator") }.getOrNull()
    val isPrivate = creator?.optBoolean("privateAccount", false) == true
    val isDiscoverable = creator?.optBoolean("discoverable", true) ?: true
    if (isPrivate || !isDiscoverable) return null
    return creator?.optString("userId", "")?.trim()?.takeIf { it.isNotBlank() }
  }

  internal suspend fun fetchWorkerDiscoverCreatorIds(
    uid: String,
    workerBaseUrl: String = this.workerBaseUrl,
  ): List<String>? {
    if (currentUserIdProvider() != uid) return null
    val workerUrl = PushDispatchClient.resolveConfiguredWorkerUrl(workerBaseUrl) ?: return null
    return try {
      val idToken = idTokenProvider()?.trim().orEmpty()
      if (idToken.isBlank()) return null
      val installationId =
        try {
          installationIdProvider()?.trim()?.takeIf { it.isNotBlank() }
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          null
        } ?: return null
      val body =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
          pushDispatchClient.fetchDiscoverCreators(
            workerBaseUrl = workerUrl,
            firebaseIdToken = idToken,
            installationId = installationId,
          )
        } ?: return null
      val json = org.json.JSONObject(body)
      val arr = json.optJSONArray("creators") ?: return emptyList()
      buildList {
        for (i in 0 until arr.length()) {
          val obj = arr.optJSONObject(i) ?: continue
          val creatorId = obj.optString("userId", "").trim()
          val isPrivate = obj.optBoolean("privateAccount", false)
          val isDiscoverable = obj.optBoolean("discoverable", true)
          if (creatorId.isNotBlank() && !isPrivate && isDiscoverable) add(creatorId)
        }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      null
    }
  }

  suspend fun publishVideoPost(
    userId: String,
    caption: String,
    visibility: String,
    secureUrl: String,
    publicId: String,
    userRepository: UserRepository? = null,
    deliveryType: String = "upload",
  ): Result<String> {
    val videoId = "vid_${UUID.randomUUID().toString().replace("-", "").take(24)}"
    val path = "videos/$videoId"
    return try {
      val uid = requireUserId()
      check(uid == userId) { "Authenticated user mismatch while publishing video." }

      val cleanCaption = caption.trim()
      val cleanVisibility = visibility.trim().lowercase()
      val cleanUrl = secureUrl.trim()
      val cleanPublicId = publicId.trim()
      val cleanDeliveryType = if (deliveryType == "authenticated") "authenticated" else "upload"

      require(cleanCaption.length <= 300) { "Caption must be 300 characters or fewer." }
      require(
        cleanVisibility == PostVisibility.EVERYONE.wireValue ||
          cleanVisibility == PostVisibility.FOLLOWERS.wireValue ||
          cleanVisibility == PostVisibility.ONLY_ME.wireValue
      ) {
        "Visibility must be public, followers, or private."
      }
      if (cleanDeliveryType != "authenticated") {
        require(cleanUrl.startsWith("https://") && cleanUrl.length in 1..500) {
          "Invalid Cloudinary secure_url."
        }
      }
      require(cleanPublicId.isNotEmpty() && cleanPublicId.length <= 500) {
        "Invalid Cloudinary public_id."
      }

      val profileRef = db.collection("users_public").document(uid)
      var profileSnap = profileRef.get().await()
      if (!profileSnap.exists() && userRepository != null) {
        val currentUser = auth.currentUser
        userRepository.ensureUserInitialized(
          userId = uid,
          email = currentUser?.email,
          displayName = currentUser?.displayName,
          avatarUrl = currentUser?.photoUrl?.toString(),
        ).getOrThrow()
        profileSnap = profileRef.get().await()
      }
      check(profileSnap.exists()) { "Creator profile is not initialized yet." }

      val authorUsername =
        profileSnap.getString("username")?.takeIf { it.length in 3..30 }
          ?: UserRepository.deriveValidUsername(auth.currentUser?.displayName, uid)

      val videoRef = db.collection("videos").document(videoId)
      val videoPayload =
        buildMap<String, Any> {
          put("authorId", uid)
          put("authorUsername", authorUsername)
          put("caption", cleanCaption)
          put("visibility", cleanVisibility)
          put("status", "ready")
          put("deliveryType", cleanDeliveryType)
          put("storagePath", cleanPublicId)
          if (cleanDeliveryType != "authenticated") {
            put("playbackUrl", cleanUrl)
          }
          put("likesCount", 0L)
          put("commentsCount", 0L)
          put("sharesCount", 0L)
          put("createdAt", FieldValue.serverTimestamp())
          put("updatedAt", FieldValue.serverTimestamp())
        }

      val batch = db.batch()
      batch.set(videoRef, videoPayload)
      batch.update(
        profileRef,
        mapOf(
          "videosCount" to FieldValue.increment(1L),
          "updatedAt" to FieldValue.serverTimestamp(),
        ),
      )
      batch.commit().await()
      Result.success(videoId)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, path)
      Result.failure(e)
    }
  }

  suspend fun deleteVideoPost(userId: String, videoId: String): Result<Unit> =
    deleteVideoPostWithCleanup(userId = userId, videoId = videoId)

  internal companion object {
    const val WORKER_DISCOVERY_TIMEOUT_MILLIS = 8000L
    const val INITIAL_FOLLOWED_AUTHORS_LIMIT = 10
    const val INITIAL_AUTHORS_WINDOW_LIMIT = 25
    const val INITIAL_SELF_VIDEOS_LIMIT = 10L
    const val INITIAL_PER_AUTHOR_VIDEOS_LIMIT = 6L
    const val INITIAL_FEED_CAP = 30
    const val PAGINATION_AUTHORS_PER_CALL = 10
    const val PAGINATION_PER_AUTHOR_LIMIT = 5L
    const val MAX_COMMENT_LENGTH = 500
    val VALID_ID_REGEX = Regex("^[a-zA-Z0-9_\\-]+$")
    val USERNAME_REGEX = Regex("^[a-z0-9_.]+$")
    val MENTION_REGEX = Regex("(?:^|[^a-z0-9_.])@([a-z0-9_.]{3,30})", RegexOption.IGNORE_CASE)

    internal fun extractMentionUsernames(
      text: String,
      authorUsername: String = "",
      replyToUsername: String? = null,
    ): List<String> =
      MENTION_REGEX.findAll(text)
        .map { it.groupValues[1].lowercase().trimEnd('.') }
        .filter { it.length >= 3 && USERNAME_REGEX.matches(it) }
        .filter { it != authorUsername && it != replyToUsername }
        .distinct()
        .take(3)
        .toList()
  }
}
