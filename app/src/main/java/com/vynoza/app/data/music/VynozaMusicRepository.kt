package com.vynoza.app.data.music

import android.content.Context
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.vynoza.app.R
import com.vynoza.app.core.studio.MusicSource
import com.vynoza.app.core.studio.MusicTrack
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.IOException

data class VynozaLibraryTrack(
  val id: String,
  val title: String,
  val artistName: String,
  val genre: String,
  val mood: String = "",
  val durationSeconds: Int,
  val fileSizeBytes: Long = 0L,
  val mimeType: String = "audio/mpeg",
  val sha256: String = "",
  val streamUrl: String,
  val cloudinaryPublicId: String = "",
  val artworkUrl: String? = null,
  val published: Boolean = true,
  val playCount: Long = 0L,
  val uploadedByUid: String = "",
  val createdAtMs: Long = 0L,
  val updatedAtMs: Long = 0L,
) {
  fun toMusicTrack(): MusicTrack =
    MusicTrack(
      id = id,
      title = title.ifBlank { "Untitled Track" },
      artistName = artistName.ifBlank { "VYNOZA Sound" },
      artistHandle = artistName.ifBlank { "VYNOZA Sound" },
      artworkUrl = artworkUrl,
      artworkLargeUrl = artworkUrl,
      durationSeconds = durationSeconds.coerceAtLeast(1),
      genre = genre,
      mood = mood,
      license = LICENSE_LABEL,
      isStreamable = published && streamUrl.isNotBlank(),
      isDownloadable = false,
      streamUrl = streamUrl,
      playCount = playCount.coerceAtLeast(0L),
      permalink = "",
      source = MusicSource.VYNOZA_LIBRARY,
    )

  companion object {
    const val LICENSE_LABEL = "VYNOZA Library"
  }
}

interface VynozaMusicSource {
  suspend fun getLibraryTracks(
    genre: String? = null,
    limit: Int = DEFAULT_LIMIT,
    forceRefresh: Boolean = false,
  ): Result<List<MusicTrack>>

  suspend fun searchTracks(
    query: String,
    limit: Int = DEFAULT_LIMIT,
  ): Result<List<MusicTrack>>

  suspend fun verifyTrackStreamable(trackId: String): Result<MusicTrack>

  fun isCachedVynozaTrack(trackId: String): Boolean

  fun invalidateCache()

  companion object {
    const val DEFAULT_LIMIT = 250
  }
}

class VynozaMusicRepository internal constructor(
  private val firestoreProvider: () -> FirebaseFirestore,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val publishedCatalogFetcher: (suspend (Int) -> List<VynozaLibraryTrack>)? = null,
) : VynozaMusicSource {

  constructor(
    firestoreProvider: () -> FirebaseFirestore,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    clockMs: () -> Long = { System.currentTimeMillis() },
  ) : this(
    firestoreProvider = firestoreProvider,
    ioDispatcher = ioDispatcher,
    clockMs = clockMs,
    publishedCatalogFetcher = null,
  )

  constructor(context: Context) : this(
    firestoreProvider = {
      val dbId = context.applicationContext.getString(R.string.firestore_database_id)
      FirebaseFirestore.getInstance(dbId)
    }
  )

  private val cacheMutex = Mutex()
  private var cachedTracks: List<VynozaLibraryTrack>? = null
  private var cacheTimestampMs: Long = 0L

  override suspend fun getLibraryTracks(
    genre: String?,
    limit: Int,
    forceRefresh: Boolean,
  ): Result<List<MusicTrack>> =
    withContext(ioDispatcher) {
      runCatching {
        val safeLimit = limit.coerceIn(1, MAX_FETCH_LIMIT)
        val allPublished = loadPublishedCatalog(limit = MAX_FETCH_LIMIT, forceRefresh = forceRefresh)
        val cleanGenre = genre?.trim()?.takeIf { it.isNotEmpty() && !it.equals("All", ignoreCase = true) }
        allPublished
          .asSequence()
          .filter { track ->
            cleanGenre == null || track.genre.equals(cleanGenre, ignoreCase = true)
          }
          .take(safeLimit)
          .map { it.toMusicTrack() }
          .toList()
      }
    }

  override suspend fun searchTracks(
    query: String,
    limit: Int,
  ): Result<List<MusicTrack>> =
    withContext(ioDispatcher) {
      val cleanQuery = query.trim()
      if (cleanQuery.isEmpty()) {
        return@withContext Result.success(emptyList())
      }
      runCatching {
        val safeLimit = limit.coerceIn(1, MAX_FETCH_LIMIT)
        val catalog = loadPublishedCatalog(limit = MAX_FETCH_LIMIT, forceRefresh = false)
        filterAndRankTracks(catalog, cleanQuery)
          .take(safeLimit)
          .map { it.toMusicTrack() }
      }
    }

  override suspend fun verifyTrackStreamable(trackId: String): Result<MusicTrack> =
    withContext(ioDispatcher) {
      val cleanId = trackId.trim()
      if (cleanId.isEmpty()) {
        return@withContext Result.failure(IOException("Missing VYNOZA track identifier."))
      }
      runCatching {
        val snap =
          firestoreProvider()
            .collection(COLLECTION_MUSIC_TRACKS)
            .document(cleanId)
            .get()
            .await()
        if (!snap.exists()) {
          throw IOException("This VYNOZA library track is no longer available.")
        }
        val parsed =
          parseDocumentSnapshot(snap)
            ?: throw IOException("This VYNOZA library track has invalid metadata.")
        if (!parsed.published || parsed.streamUrl.isBlank()) {
          throw IOException("\"${parsed.title}\" is not currently published in the VYNOZA library.")
        }
        parsed.toMusicTrack()
      }
    }

  override fun isCachedVynozaTrack(trackId: String): Boolean {
    val cleanId = trackId.trim()
    if (cleanId.startsWith(VYNOZA_TRACK_ID_PREFIX)) return true
    return cachedTracks?.any { it.id == cleanId } == true
  }

  override fun invalidateCache() {
    cachedTracks = null
    cacheTimestampMs = 0L
  }

  private suspend fun loadPublishedCatalog(
    limit: Int,
    forceRefresh: Boolean,
  ): List<VynozaLibraryTrack> =
    cacheMutex.withLock {
      val now = clockMs()
      val existing = cachedTracks
      if (!forceRefresh && existing != null && (now - cacheTimestampMs) < CACHE_TTL_MS) {
        return existing
      }
      val rawTracks =
        if (publishedCatalogFetcher != null) {
          publishedCatalogFetcher.invoke(limit)
        } else {
          val snapshot =
            firestoreProvider()
              .collection(COLLECTION_MUSIC_TRACKS)
              .whereEqualTo("published", true)
              .limit(limit.toLong().coerceIn(1L, MAX_FETCH_LIMIT.toLong()))
              .get()
              .await()
          snapshot.documents.mapNotNull(::parseDocumentSnapshot)
        }
      val parsed =
        rawTracks
          .filter { it.published && it.streamUrl.isNotBlank() }
          .sortedWith(
            compareByDescending<VynozaLibraryTrack> { it.createdAtMs }
              .thenBy { it.title.lowercase() }
          )
      if (parsed.isNotEmpty()) {
        cachedTracks = parsed
        cacheTimestampMs = now
      } else {
        cachedTracks = null
        cacheTimestampMs = 0L
      }
      parsed
    }

  companion object {
    const val COLLECTION_MUSIC_TRACKS = "music_tracks"
    const val VYNOZA_TRACK_ID_PREFIX = "vyz_"
    private const val CACHE_TTL_MS = 60_000L
    private const val MAX_FETCH_LIMIT = 500

    fun filterAndRankTracks(
      tracks: List<VynozaLibraryTrack>,
      query: String,
    ): List<VynozaLibraryTrack> {
      val needle = query.trim().lowercase()
      if (needle.isEmpty()) return tracks
      return tracks
        .asSequence()
        .mapNotNull { track ->
          val titleLower = track.title.lowercase()
          val artistLower = track.artistName.lowercase()
          val genreLower = track.genre.lowercase()
          val moodLower = track.mood.lowercase()
          val score =
            when {
              titleLower == needle -> 4
              titleLower.startsWith(needle) -> 3
              titleLower.contains(needle) || artistLower.contains(needle) -> 2
              genreLower.contains(needle) || moodLower.contains(needle) -> 1
              else -> 0
            }
          if (score > 0) track to score else null
        }
        .sortedWith(
          compareByDescending<Pair<VynozaLibraryTrack, Int>> { it.second }
            .thenByDescending { it.first.createdAtMs }
            .thenBy { it.first.title.lowercase() }
        )
        .map { it.first }
        .toList()
    }

    internal fun parseDocumentSnapshot(doc: DocumentSnapshot): VynozaLibraryTrack? {
      if (!doc.exists()) return null
      val id = doc.getString("trackId")?.trim()?.takeIf { it.isNotEmpty() } ?: doc.id
      val title = doc.getString("title")?.trim().orEmpty()
      val streamUrl = doc.getString("streamUrl")?.trim().orEmpty()
      if (id.isEmpty() || title.isEmpty() || streamUrl.isEmpty()) return null
      val published = doc.getBoolean("published") ?: false
      val duration = (doc.getLong("durationSeconds") ?: 30L).toInt().coerceAtLeast(1)
      val fileSize = (doc.getLong("fileSizeBytes") ?: 0L).coerceAtLeast(0L)
      val playCount = (doc.getLong("playCount") ?: 0L).coerceAtLeast(0L)
      val createdAtMs = extractTimestampMs(doc, "createdAt")
      val updatedAtMs = extractTimestampMs(doc, "updatedAt")
      return VynozaLibraryTrack(
        id = id,
        title = title,
        artistName = doc.getString("artistName")?.trim().orEmpty().ifBlank { "VYNOZA Sound" },
        genre = doc.getString("genre")?.trim().orEmpty(),
        mood = doc.getString("mood")?.trim().orEmpty(),
        durationSeconds = duration,
        fileSizeBytes = fileSize,
        mimeType = doc.getString("mimeType")?.trim().orEmpty().ifBlank { "audio/mpeg" },
        sha256 = doc.getString("sha256")?.trim().orEmpty(),
        streamUrl = streamUrl,
        cloudinaryPublicId = doc.getString("cloudinaryPublicId")?.trim().orEmpty(),
        artworkUrl = doc.getString("artworkUrl")?.trim()?.takeIf { it.isNotBlank() },
        published = published,
        playCount = playCount,
        uploadedByUid = doc.getString("uploadedByUid")?.trim().orEmpty(),
        createdAtMs = createdAtMs,
        updatedAtMs = updatedAtMs,
      )
    }

    private fun extractTimestampMs(doc: DocumentSnapshot, field: String): Long {
      val raw = doc.get(field, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
      return when (raw) {
        is Timestamp -> raw.toDate().time
        is Number -> raw.toLong()
        else -> 0L
      }
    }
  }
}

class CompositeMusicRepository(
  private val audiusRepository: MusicRepository,
  private val vynozaRepository: VynozaMusicSource,
) : MusicRepository {

  override suspend fun getVynozaLibraryTracks(
    genre: String?,
    limit: Int,
    forceRefresh: Boolean,
  ): Result<List<MusicTrack>> =
    vynozaRepository.getLibraryTracks(genre = genre, limit = limit, forceRefresh = forceRefresh)

  override suspend fun getTrendingTracks(
    genre: String?,
    timeWindow: String,
    limit: Int,
  ): Result<List<MusicTrack>> =
    audiusRepository.getTrendingTracks(genre = genre, timeWindow = timeWindow, limit = limit)

  override suspend fun getRecommendedTracks(
    preferredGenres: List<String>,
    limit: Int,
  ): Result<List<MusicTrack>> =
    audiusRepository.getRecommendedTracks(preferredGenres = preferredGenres, limit = limit)

  override suspend fun searchTracks(
    query: String,
    limit: Int,
  ): Result<List<MusicTrack>> = coroutineScope {
    val cleanQuery = query.trim()
    if (cleanQuery.isEmpty()) {
      return@coroutineScope Result.success(emptyList())
    }
    val vynozaDeferred = async { vynozaRepository.searchTracks(cleanQuery, limit = limit) }
    val audiusDeferred = async { audiusRepository.searchTracks(cleanQuery, limit = limit) }
    val vynozaResult = vynozaDeferred.await()
    val audiusResult = audiusDeferred.await()

    val combined =
      (vynozaResult.getOrDefault(emptyList()) + audiusResult.getOrDefault(emptyList()))
        .distinctBy { it.id }

    if (vynozaResult.isSuccess || audiusResult.isSuccess) {
      Result.success(combined)
    } else {
      Result.failure(
        vynozaResult.exceptionOrNull()
          ?: audiusResult.exceptionOrNull()
          ?: IOException("Unable to search music right now.")
      )
    }
  }

  override suspend fun verifyTrackStreamable(trackId: String): Result<MusicTrack> {
    val cleanId = trackId.trim()
    return if (
      cleanId.startsWith(VynozaMusicRepository.VYNOZA_TRACK_ID_PREFIX) ||
        vynozaRepository.isCachedVynozaTrack(cleanId)
    ) {
      vynozaRepository.verifyTrackStreamable(cleanId)
    } else {
      audiusRepository.verifyTrackStreamable(cleanId)
    }
  }
}
