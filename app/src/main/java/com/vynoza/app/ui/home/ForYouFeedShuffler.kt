package com.vynoza.app.ui.home

import com.vynoza.app.core.model.VideoPost
import kotlin.random.Random

/**
 * Pure, deterministic-when-seeded shuffling and creator-mixing engine for the VYNOZA For You feed.
 *
 * Guarantees:
 * - Deduplicates videos by ID.
 * - Prioritizes unseen videos ahead of videos already viewed in the current browsing session.
 * - Diversifies creators via shuffled round-robin interleaving, avoiding back-to-back videos
 *   from the same creator whenever another creator still has videos in the pool.
 * - Supports an anti-repeat guard for the leading video on refresh/re-open when >= 2 videos exist.
 * - Supports stable ordering across unrelated state updates (likes, saves, follows) and appends
 *   newly paginated videos cleanly without reordering videos already in the viewport.
 */
class ForYouFeedShuffler {

  fun shuffle(
    videos: List<VideoPost>,
    seed: Long,
    sessionSeenIds: Set<String> = emptySet(),
    previousLeadingVideoId: String? = null,
    pinnedVideo: VideoPost? = null,
  ): List<VideoPost> {
    if (videos.isEmpty() && pinnedVideo == null) return emptyList()

    val pinnedId = pinnedVideo?.id?.takeIf { it.isNotBlank() }
    val uniquePool =
      buildList {
        val seen = HashSet<String>(videos.size)
        videos.forEach { post ->
          if (post.id.isNotBlank() && post.id != pinnedId && seen.add(post.id)) {
            add(post)
          }
        }
      }

    val rng = Random(seed)
    val unseen = ArrayList<VideoPost>()
    val seenInSession = ArrayList<VideoPost>()
    for (post in uniquePool) {
      if (post.id in sessionSeenIds) {
        seenInSession.add(post)
      } else {
        unseen.add(post)
      }
    }

    val shuffledUnseen =
      interleaveByCreator(
        videos = unseen,
        rng = rng,
        avoidLeadingVideoId = previousLeadingVideoId,
      )
    val shuffledSeen =
      interleaveByCreator(
        videos = seenInSession,
        rng = rng,
        avoidLeadingAuthorId = shuffledUnseen.lastOrNull()?.authorId,
        avoidLeadingVideoId = if (shuffledUnseen.isEmpty()) previousLeadingVideoId else null,
      )

    val combined = ArrayList<VideoPost>(uniquePool.size + if (pinnedVideo != null && pinnedId != null) 1 else 0)
    if (pinnedVideo != null && pinnedId != null) {
      combined.add(pinnedVideo)
    }
    combined.addAll(shuffledUnseen)
    combined.addAll(shuffledSeen)
    return combined
  }

  /**
   * Preserves the existing on-screen order for IDs already placed in the current epoch,
   * while appending any newly loaded or paginated videos in creator-diversified shuffled order.
   */
  fun mergeStableOrder(
    currentPool: List<VideoPost>,
    existingOrderIds: List<String>,
    seed: Long,
    sessionSeenIds: Set<String> = emptySet(),
    previousLeadingVideoId: String? = null,
    pinnedVideo: VideoPost? = null,
  ): List<VideoPost> {
    if (existingOrderIds.isEmpty()) {
      return shuffle(
        videos = currentPool,
        seed = seed,
        sessionSeenIds = sessionSeenIds,
        previousLeadingVideoId = previousLeadingVideoId,
        pinnedVideo = pinnedVideo,
      )
    }

    val pinnedId = pinnedVideo?.id?.takeIf { it.isNotBlank() }
    val byId = LinkedHashMap<String, VideoPost>(currentPool.size + 1)
    for (post in currentPool) {
      if (post.id.isNotBlank()) byId[post.id] = post
    }
    if (pinnedVideo != null && pinnedId != null) {
      byId[pinnedId] = pinnedVideo
    }

    val result = ArrayList<VideoPost>(byId.size)
    val placed = HashSet<String>(byId.size)

    if (pinnedVideo != null && pinnedId != null) {
      result.add(pinnedVideo)
      placed.add(pinnedId)
    }

    for (id in existingOrderIds) {
      if (id in placed) continue
      val post = byId[id] ?: continue
      result.add(post)
      placed.add(id)
    }

    val newAdditions = byId.values.filter { it.id !in placed }
    if (newAdditions.isNotEmpty()) {
      val tailSeed = seed xor (existingOrderIds.size.toLong() * GOLDEN_GAMMA)
      val shuffledNew =
        interleaveByCreator(
          videos = newAdditions,
          rng = Random(tailSeed),
          avoidLeadingAuthorId = result.lastOrNull()?.authorId,
        )
      result.addAll(shuffledNew)
    }

    return result
  }

  private fun interleaveByCreator(
    videos: List<VideoPost>,
    rng: Random,
    avoidLeadingAuthorId: String? = null,
    avoidLeadingVideoId: String? = null,
  ): List<VideoPost> {
    if (videos.size <= 1) return videos.toList()

    val grouped = videos.groupBy { it.authorId }
    val shuffledCreatorKeys = grouped.keys.toMutableList().apply { shuffle(rng) }
    val buckets = LinkedHashMap<String, ArrayDeque<VideoPost>>(shuffledCreatorKeys.size)
    for (creator in shuffledCreatorKeys) {
      val creatorVideos = grouped.getValue(creator).toMutableList().apply { shuffle(rng) }
      buckets[creator] = ArrayDeque(creatorVideos)
    }

    val result = ArrayList<VideoPost>(videos.size)
    var lastAuthor: String? = avoidLeadingAuthorId
    var remainingTotal = videos.size

    while (buckets.isNotEmpty()) {
      val nonRepeating = buckets.keys.filter { it != lastAuthor }
      val candidateCreators = if (nonRepeating.isNotEmpty()) nonRepeating else buckets.keys.toList()

      // Avoid leaving a creator with > half of remaining videos trapped at the end back-to-back.
      val maxRemaining = candidateCreators.maxOf { buckets.getValue(it).size }
      val mustDrainLeaders =
        candidateCreators.filter { buckets.getValue(it).size * 2 >= remainingTotal }
      val weightedPool =
        when {
          mustDrainLeaders.isNotEmpty() -> mustDrainLeaders
          maxRemaining > 1 && remainingTotal <= candidateCreators.size * 2 ->
            candidateCreators.filter { buckets.getValue(it).size == maxRemaining }
          else -> candidateCreators
        }

      // On the first video, avoid picking the previous leading video when another option exists.
      val eligibleFirstCreators =
        if (result.isEmpty() && avoidLeadingVideoId != null && remainingTotal > 1) {
          val canLeadWithoutRepeat =
            weightedPool.filter { creator ->
              val q = buckets.getValue(creator)
              q.size > 1 || q.first().id != avoidLeadingVideoId
            }
          if (canLeadWithoutRepeat.isNotEmpty()) {
            canLeadWithoutRepeat
          } else {
            candidateCreators.filter { creator ->
              val q = buckets.getValue(creator)
              q.size > 1 || q.first().id != avoidLeadingVideoId
            }.ifEmpty { weightedPool }
          }
        } else {
          weightedPool
        }

      val chosenCreator = eligibleFirstCreators[rng.nextInt(eligibleFirstCreators.size)]
      val queue = buckets.getValue(chosenCreator)
      val picked =
        if (
          result.isEmpty() &&
          avoidLeadingVideoId != null &&
          queue.first().id == avoidLeadingVideoId &&
          queue.size > 1
        ) {
          val first = queue.removeFirst()
          val second = queue.removeFirst()
          queue.addLast(first)
          second
        } else {
          queue.removeFirst()
        }

      result.add(picked)
      lastAuthor = picked.authorId
      remainingTotal -= 1
      if (queue.isEmpty()) {
        buckets.remove(chosenCreator)
      }
    }

    return result
  }

  private companion object {
    const val GOLDEN_GAMMA = -7046029254386353131L
  }
}
