package com.vynoza.app

import android.os.Looper
import com.google.firebase.Timestamp
import com.vynoza.app.core.model.BlockedAccount
import com.vynoza.app.core.model.FollowEdge
import com.vynoza.app.core.model.FollowerEdge
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoComment
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.data.repository.VynozaUserSource
import com.vynoza.app.data.repository.VynozaVideoSource
import com.vynoza.app.ui.home.ForYouFeedShuffler
import com.vynoza.app.ui.home.HomeFeedTab
import com.vynoza.app.ui.home.HomeViewModel
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ForYouFeedShufflingTest {

  private val shuffler = ForYouFeedShuffler()

  private fun sampleVideos(): List<VideoPost> = listOf(
    VideoPost(id = "a1", authorId = "creator_a", authorUsername = "alpha", caption = "Clip A1 #drama", createdAt = Timestamp(1000, 0)),
    VideoPost(id = "a2", authorId = "creator_a", authorUsername = "alpha", caption = "Clip A2", createdAt = Timestamp(900, 0)),
    VideoPost(id = "a3", authorId = "creator_a", authorUsername = "alpha", caption = "Clip A3", createdAt = Timestamp(800, 0)),
    VideoPost(id = "b1", authorId = "creator_b", authorUsername = "beta", caption = "Clip B1 #community", createdAt = Timestamp(950, 0)),
    VideoPost(id = "b2", authorId = "creator_b", authorUsername = "beta", caption = "Clip B2", createdAt = Timestamp(850, 0)),
    VideoPost(id = "c1", authorId = "creator_c", authorUsername = "gamma", caption = "Clip C1", createdAt = Timestamp(920, 0)),
    VideoPost(id = "c2", authorId = "creator_c", authorUsername = "gamma", caption = "Clip C2", createdAt = Timestamp(700, 0)),
    VideoPost(id = "d1", authorId = "creator_d", authorUsername = "delta", caption = "Clip D1", createdAt = Timestamp(980, 0)),
  )

  @Test
  fun `for you shuffler produces varied ordering across seeds and preserves all unique videos`() {
    val videos = sampleVideos()
    val firstOrder = shuffler.shuffle(videos = videos, seed = 101L).map { it.id }
    val secondOrder = shuffler.shuffle(videos = videos, seed = 202L).map { it.id }
    val thirdOrder = shuffler.shuffle(videos = videos, seed = 303L).map { it.id }

    assertEquals(videos.map { it.id }.toSet(), firstOrder.toSet())
    assertEquals(videos.size, firstOrder.size)
    assertTrue(
      "Expected varied ordering across different session seeds",
      firstOrder != secondOrder || secondOrder != thirdOrder,
    )
  }

  @Test
  fun `for you shuffler avoids repeating leading video when multiple videos exist`() {
    val videos = sampleVideos()
    val initial = shuffler.shuffle(videos = videos, seed = 42L)
    val initialFirst = initial.first().id

    repeat(10) { idx ->
      val refreshed = shuffler.shuffle(
        videos = videos,
        seed = 42L + idx + 1L,
        previousLeadingVideoId = initialFirst,
      )
      assertNotEquals(
        "Leading video should rotate away from previous leading video on refresh",
        initialFirst,
        refreshed.first().id,
      )
    }
  }

  @Test
  fun `for you shuffler mixes creators and avoids back to back same creator when alternatives exist`() {
    val videos = listOf(
      VideoPost(id = "a1", authorId = "a"),
      VideoPost(id = "a2", authorId = "a"),
      VideoPost(id = "a3", authorId = "a"),
      VideoPost(id = "b1", authorId = "b"),
      VideoPost(id = "b2", authorId = "b"),
      VideoPost(id = "c1", authorId = "c"),
      VideoPost(id = "c2", authorId = "c"),
    )

    repeat(15) { seed ->
      val result = shuffler.shuffle(videos = videos, seed = seed.toLong() + 1L)
      assertEquals(videos.size, result.size)
      for (i in 1 until result.size) {
        assertNotEquals(
          "Back-to-back videos from creator ${result[i].authorId} at index $i (seed=$seed)",
          result[i - 1].authorId,
          result[i].authorId,
        )
      }
    }
  }

  @Test
  fun `for you shuffler deprioritizes videos already viewed in the current browsing session`() {
    val videos = sampleVideos()
    val seenIds = setOf("a1", "b1", "c1", "d1")
    val shuffled = shuffler.shuffle(videos = videos, seed = 77L, sessionSeenIds = seenIds)

    val firstHalfIds = shuffled.take(videos.size - seenIds.size).map { it.id }.toSet()
    val secondHalfIds = shuffled.drop(videos.size - seenIds.size).map { it.id }.toSet()

    assertTrue("Unseen videos should appear before seen videos", firstHalfIds.none { it in seenIds })
    assertEquals("Seen videos should still remain available after unseen videos", seenIds, secondHalfIds)

    // When every video has been seen, the feed still stays populated and avoids empty state.
    val allSeenResult = shuffler.shuffle(
      videos = videos,
      seed = 88L,
      sessionSeenIds = videos.map { it.id }.toSet(),
    )
    assertEquals(videos.size, allSeenResult.size)
  }

  @Test
  fun `mergeStableOrder keeps existing order untouched and appends newly paginated videos`() {
    val initial = sampleVideos().take(4)
    val initialOrder = shuffler.shuffle(videos = initial, seed = 55L).map { it.id }

    val expandedPool = initial + listOf(
      VideoPost(id = "e1", authorId = "creator_e"),
      VideoPost(id = "f1", authorId = "creator_f"),
    )
    val merged = shuffler.mergeStableOrder(
      currentPool = expandedPool,
      existingOrderIds = initialOrder,
      seed = 55L,
    )

    assertEquals(initialOrder, merged.take(4).map { it.id })
    assertEquals(setOf("e1", "f1"), merged.drop(4).map { it.id }.toSet())
  }

  @Test
  fun `pinned deep link video stays first without duplication`() {
    val videos = sampleVideos()
    val pinned = videos.first { it.id == "c2" }
    val shuffled = shuffler.shuffle(videos = videos, seed = 19L, pinnedVideo = pinned)
    assertEquals("c2", shuffled.first().id)
    assertEquals(1, shuffled.count { it.id == "c2" })
    assertEquals(videos.size, shuffled.size)
  }

  @Test
  fun `home viewModel shuffles for you, stays stable on likes, paginates cleanly, and keeps following chronological`() {
    val initialVideos = sampleVideos()
    val page2Videos = listOf(
      VideoPost(id = "p1", authorId = "creator_p", authorUsername = "pi", caption = "Paginated 1", createdAt = Timestamp(600, 0)),
      VideoPost(id = "p2", authorId = "creator_q", authorUsername = "qu", caption = "Paginated 2", createdAt = Timestamp(500, 0)),
    )
    val backend = ShuffleFakeBackend(
      initialVideos = initialVideos,
      paginatedVideos = page2Videos,
      following = listOf(
        FollowEdge(followerId = "me", targetUserId = "creator_a", targetUsername = "alpha"),
        FollowEdge(followerId = "me", targetUserId = "creator_b", targetUsername = "beta"),
      ),
    )

    val seedCounter = AtomicInteger(0)
    val seeds = listOf(11L, 99L, 222L)
    val vm = HomeViewModel(
      videoRepository = backend,
      userRepository = backend,
      currentUserId = "me",
      seedGenerator = { seeds[seedCounter.getAndIncrement() % seeds.size] },
    )

    val scope = CoroutineScope(Dispatchers.Main.immediate)
    val collector = scope.launch { vm.feedState.collect {} }
    try {
      fun awaitIds(predicate: (List<String>) -> Boolean): List<String> {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
          Shadows.shadowOf(Looper.getMainLooper()).idle()
          val current = (vm.feedState.value as? UiState.Success)?.data?.videos?.map { it.id }
          if (current != null && predicate(current)) return current
          Thread.sleep(10L)
        }
        val actual = (vm.feedState.value as? UiState.Success)?.data?.videos?.map { it.id } ?: emptyList()
        assertTrue("Condition not met within timeout; actual=$actual", predicate(actual))
        return actual
      }

      val initialForYou = awaitIds { it.size == initialVideos.size }

      // Liking a video must NOT reshuffle the active For You feed.
      backend.setLiked(setOf(initialForYou.first()))
      val afterLike = awaitIds { it.size == initialVideos.size }
      assertEquals(initialForYou, afterLike)

      // Approaching end of For You triggers bounded pagination and appends without reordering.
      vm.loadMoreForYouIfNeeded(currentPage = initialForYou.size - 2, totalCount = initialForYou.size)
      val afterPagination = awaitIds { it.size == initialVideos.size + page2Videos.size }
      assertEquals(initialForYou, afterPagination.take(initialForYou.size))
      assertEquals(setOf("p1", "p2"), afterPagination.drop(initialForYou.size).toSet())
      assertEquals(1, backend.paginationCalls)

      // Mark first 3 videos seen and refresh -> new leading video & seen videos pushed back.
      val seenThree = afterPagination.take(3).toSet()
      seenThree.forEach { vm.markVideoViewed(it) }
      vm.refreshForYouFeed()
      val refreshed = awaitIds { it.first() != afterPagination.first() }
      assertNotEquals(afterPagination.first(), refreshed.first())
      assertTrue(
        "Unseen videos should precede recently viewed ones after refresh",
        refreshed.take(refreshed.size - seenThree.size).none { it in seenThree },
      )

      // Following tab stays strictly chronological descending (NOT randomly shuffled).
      vm.selectTab(HomeFeedTab.FOLLOWING)
      val followingOrder = awaitIds { it.size == 5 }
      assertEquals(listOf("a1", "b1", "a2", "b2", "a3"), followingOrder)

      // Both discovery lanes reach every eligible public post, not only keyword matches.
      val allPublicIds = setOf("a1", "a2", "a3", "b1", "b2")
      vm.selectTab(HomeFeedTab.DRAMA)
      assertEquals(allPublicIds, awaitIds { it.size == allPublicIds.size }.toSet())

      vm.selectTab(HomeFeedTab.COMMUNITY)
      assertEquals(allPublicIds, awaitIds { it.size == allPublicIds.size }.toSet())
    } finally {
      collector.cancel()
    }
  }
}

private class ShuffleFakeBackend(
  initialVideos: List<VideoPost>,
  private val paginatedVideos: List<VideoPost> = emptyList(),
  following: List<FollowEdge> = emptyList(),
) : VynozaUserSource, VynozaVideoSource {
  private val videosFlow = MutableStateFlow(initialVideos)
  private val followingFlow = MutableStateFlow(following)
  private val likedFlow = MutableStateFlow<Set<String>>(emptySet())
  private val profilesFlow = MutableStateFlow<Map<String, UserPublicProfile>>(emptyMap())
  private var paginatedServed = false
  var paginationCalls = 0
    private set

  fun setLiked(ids: Set<String>) {
    likedFlow.value = ids
  }

  override fun observePublicProfile(userId: String): Flow<UserPublicProfile?> = flowOf(profilesFlow.value[userId])
  override fun observeDiscoverCreators(): Flow<List<UserPublicProfile>> = flowOf(emptyList())
  override fun observeFollowers(userId: String): Flow<List<FollowerEdge>> = flowOf(emptyList())
  override fun observeFollowing(userId: String): Flow<List<FollowEdge>> = followingFlow.asStateFlow()
  override fun observeBlockedUsers(userId: String): Flow<List<BlockedAccount>> = flowOf(emptyList())
  override fun observeCachedProfiles() = profilesFlow.asStateFlow()
  override suspend fun updatePublicProfile(userId: String, displayName: String, username: String, bio: String): Result<Unit> = Result.success(Unit)
  override suspend fun followCreator(currentUserId: String, currentUsername: String, target: UserPublicProfile): Result<Unit> = Result.success(Unit)
  override suspend fun unfollowCreator(currentUserId: String, targetUserId: String): Result<Unit> = Result.success(Unit)

  override fun observePublicFeed(): Flow<List<VideoPost>> = videosFlow.asStateFlow()
  override suspend fun fetchNextPublicFeedPage(
    excludedVideoIds: Set<String>,
    pageSize: Int,
    rotationSeed: Long,
  ): List<VideoPost> {
    paginationCalls += 1
    if (paginatedServed) return emptyList()
    paginatedServed = true
    return paginatedVideos.filter { it.id !in excludedVideoIds }.take(pageSize)
  }

  override fun resetPublicFeedPagination() {
    paginatedServed = false
  }

  override fun observeUserVideos(userId: String): Flow<List<VideoPost>> =
    flowOf(videosFlow.value.filter { it.authorId == userId })
  override fun observeUserPublicVideos(userId: String, limit: Long): Flow<List<VideoPost>> =
    flowOf(videosFlow.value.filter { it.authorId == userId }.take(limit.toInt()))
  override fun observeLikedVideoIds(userId: String): Flow<Set<String>> = likedFlow.asStateFlow()
  override fun observeSavedVideoIds(userId: String): Flow<List<String>> = flowOf(emptyList())
  override fun observeVideoComments(videoId: String): Flow<List<VideoComment>> = flowOf(emptyList())
  override suspend fun toggleVideoLike(userId: String, videoId: String, expectedCurrentlyLiked: Boolean?, actorUsername: String?): Result<Boolean> =
    Result.success(!(expectedCurrentlyLiked ?: false))
  override suspend fun toggleVideoSave(userId: String, videoId: String, expectedCurrentlySaved: Boolean?): Result<Boolean> =
    Result.success(!(expectedCurrentlySaved ?: false))
  override suspend fun addComment(userId: String, videoId: String, text: String): Result<VideoComment> =
    Result.success(VideoComment(id = "c1", videoId = videoId, authorId = userId, text = text))
  override suspend fun deleteComment(userId: String, videoId: String, commentId: String): Result<Unit> = Result.success(Unit)
  override suspend fun getVideoById(videoId: String): Result<VideoPost?> =
    Result.success(videosFlow.value.firstOrNull { it.id == videoId })
}
