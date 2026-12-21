package com.vynoza.app

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.vynoza.app.core.model.FollowEdge
import com.vynoza.app.core.model.FollowerEdge
import com.vynoza.app.core.model.PostVisibility
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoComment
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.data.repository.VynozaUserSource
import com.vynoza.app.data.repository.VynozaVideoSource
import com.vynoza.app.ui.components.CommentsBottomSheet
import com.vynoza.app.ui.components.VideoCommentsUiState
import com.vynoza.app.ui.components.VynozaVerifiedBadge
import com.vynoza.app.ui.components.VynozaVideoThumbnailTile
import com.vynoza.app.ui.profile.FollowingAccountsScreen
import com.vynoza.app.ui.profile.FollowingAccountsViewModel
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import com.vynoza.app.ui.profile.ProfileConnectionTab
import com.vynoza.app.ui.profile.ProfileConnectionsScreen
import com.vynoza.app.ui.profile.ProfileConnectionsViewModel
import com.vynoza.app.ui.profile.ProfileScreen
import com.vynoza.app.ui.profile.ProfileViewModel
import com.vynoza.app.ui.profile.PublicProfileScreen
import com.vynoza.app.ui.profile.PublicProfileViewModel
import com.vynoza.app.ui.theme.VynozaTheme
import kotlin.math.abs
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OwnerVerifiedBadgeTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private val realOwner =
    UserPublicProfile(
      userId = "real_owner_uid_99",
      username = "founder",
      displayName = "Platform Founder",
      verifiedOwner = true,
      showFollowersList = true,
      showFollowingList = true,
    )

  private val vynozaImposter =
    UserPublicProfile(
      userId = "imposter_uid_123",
      username = "vynoza",
      displayName = "VYNOZA Official Fake",
      verifiedOwner = false,
      showFollowersList = true,
      showFollowingList = true,
    )

  private val viewer =
    UserPublicProfile(
      userId = "viewer_1",
      username = "viewer_one",
      displayName = "Viewer",
      verifiedOwner = false,
    )

  @Test
  fun verifiedBadge_exposesOfficialContentDescription() {
    composeTestRule.setContent {
      VynozaTheme {
        VynozaVerifiedBadge(testTag = "official_badge_sample")
      }
    }

    composeTestRule
      .onNodeWithTag("official_badge_sample")
      .assertIsDisplayed()
      .assertContentDescriptionEquals("Official verified VYNOZA owner")
  }

  @Test
  fun videoThumbnailTile_showsBadgeOnlyForVerifiedOwner_notForVynozaImposter() {
    val ownerVideo =
      VideoPost(
        id = "vid_owner",
        authorId = realOwner.userId,
        authorUsername = realOwner.username,
        caption = "Launch announcement",
        playbackUrl = "https://res.cloudinary.com/demo/video/upload/v1/owner.mp4",
        visibility = PostVisibility.EVERYONE.wireValue,
      )
    val imposterVideo =
      VideoPost(
        id = "vid_imposter",
        authorId = vynozaImposter.userId,
        authorUsername = vynozaImposter.username,
        caption = "Fake official clip",
        playbackUrl = "https://res.cloudinary.com/demo/video/upload/v1/fake.mp4",
        visibility = PostVisibility.EVERYONE.wireValue,
      )

    composeTestRule.setContent {
      VynozaTheme {
        Column {
          VynozaVideoThumbnailTile(
            video = ownerVideo,
            isLiked = false,
            onClick = {},
            creatorUsername = realOwner.username,
            creatorDisplayName = realOwner.displayName,
            creatorVerified = realOwner.verifiedOwner,
            showCreatorBadge = true,
          )
          VynozaVideoThumbnailTile(
            video = imposterVideo,
            isLiked = false,
            onClick = {},
            creatorUsername = vynozaImposter.username,
            creatorDisplayName = vynozaImposter.displayName,
            creatorVerified = vynozaImposter.verifiedOwner,
            showCreatorBadge = true,
          )
        }
      }
    }

    composeTestRule.onNodeWithTag("tile_verified_badge_vid_owner", useUnmergedTree = true).assertExists()
    composeTestRule.onNodeWithTag("tile_verified_badge_vid_imposter", useUnmergedTree = true).assertDoesNotExist()
  }

  @Test
  fun commentsSheet_showsBadgeOnlyForVerifiedOwner_notForVynozaImposter() {
    val ownerComment =
      VideoComment(
        id = "cmt_owner",
        videoId = "vid_1",
        authorId = realOwner.userId,
        authorUsername = realOwner.username,
        authorDisplayName = realOwner.displayName,
        text = "Welcome to VYNOZA!",
      )
    val imposterComment =
      VideoComment(
        id = "cmt_imposter",
        videoId = "vid_1",
        authorId = vynozaImposter.userId,
        authorUsername = vynozaImposter.username,
        authorDisplayName = vynozaImposter.displayName,
        text = "I am totally official",
      )

    composeTestRule.setContent {
      VynozaTheme {
        CommentsBottomSheet(
          videoCommentsCount = 2L,
          currentUserId = viewer.userId,
          state =
            VideoCommentsUiState(
              activeVideoId = "vid_1",
              comments = listOf(ownerComment, imposterComment),
              authorProfiles =
                mapOf(
                  realOwner.userId to realOwner,
                  vynozaImposter.userId to vynozaImposter,
                ),
            ),
          onDismiss = {},
          onRetryLoad = {},
          onDraftChanged = {},
          onSubmitComment = {},
          onDeleteComment = {},
          onClearError = {},
        )
      }
    }

    composeTestRule.onNodeWithTag("comment_verified_badge_cmt_owner", useUnmergedTree = true).assertExists()
    composeTestRule.onNodeWithTag("comment_verified_badge_cmt_imposter", useUnmergedTree = true).assertDoesNotExist()
  }

  @Test
  fun publicProfileScreen_showsBadgesForRealOwnerEvenWithoutVynozaUsername() {
    val userRepo = FakeBadgeUserSource(mapOf(realOwner.userId to realOwner, viewer.userId to viewer))
    val vm = PublicProfileViewModel(userRepo, FakeBadgeVideoSource(), realOwner.userId, viewer.userId)

    composeTestRule.setContent {
      VynozaTheme {
        PublicProfileScreen(viewModel = vm, onBack = {})
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("public_profile_top_verified_badge", useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithTag("public_profile_verified_badge", useUnmergedTree = true).assertIsDisplayed()
  }

  @Test
  fun publicProfileScreen_hidesBadgesForVynozaUsernameImposter() {
    val userRepo = FakeBadgeUserSource(mapOf(vynozaImposter.userId to vynozaImposter, viewer.userId to viewer))
    val vm = PublicProfileViewModel(userRepo, FakeBadgeVideoSource(), vynozaImposter.userId, viewer.userId)

    composeTestRule.setContent {
      VynozaTheme {
        PublicProfileScreen(viewModel = vm, onBack = {})
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("public_profile_top_verified_badge", useUnmergedTree = true).assertDoesNotExist()
    composeTestRule.onNodeWithTag("public_profile_verified_badge", useUnmergedTree = true).assertDoesNotExist()
  }

  @Test
  fun connectionsAndFollowingLists_showBadgeOnlyForVerifiedOwner() {
    val userRepo =
      FakeBadgeUserSource(
        profiles =
          mapOf(
            viewer.userId to viewer,
            realOwner.userId to realOwner,
            vynozaImposter.userId to vynozaImposter,
          ),
        followersByUser =
          mapOf(
            viewer.userId to
              listOf(
                FollowerEdge(followerId = realOwner.userId, followerUsername = realOwner.username),
                FollowerEdge(followerId = vynozaImposter.userId, followerUsername = vynozaImposter.username),
              ),
          ),
        followingByUser =
          mapOf(
            viewer.userId to
              listOf(
                FollowEdge(targetUserId = realOwner.userId, targetUsername = realOwner.username),
                FollowEdge(targetUserId = vynozaImposter.userId, targetUsername = vynozaImposter.username),
              ),
          ),
      )

    val connectionsVm =
      ProfileConnectionsViewModel(
        userRepository = userRepo,
        targetUserId = viewer.userId,
        currentUserId = viewer.userId,
        initialTab = ProfileConnectionTab.FOLLOWERS,
      )
    val followingVm = FollowingAccountsViewModel(userRepository = userRepo, currentUserId = viewer.userId)

    composeTestRule.setContent {
      VynozaTheme {
        Column {
          ProfileConnectionsScreen(
            viewModel = connectionsVm,
            onBack = {},
            onOpenCreatorProfile = {},
          )
          FollowingAccountsScreen(
            viewModel = followingVm,
            onBack = {},
            onOpenCreatorProfile = {},
          )
        }
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule
      .onNodeWithTag("connections_verified_badge_${realOwner.userId}", useUnmergedTree = true)
      .assertExists()
    composeTestRule
      .onNodeWithTag("connections_verified_badge_${vynozaImposter.userId}", useUnmergedTree = true)
      .assertDoesNotExist()
    composeTestRule
      .onNodeWithTag("following_verified_badge_${realOwner.userId}", useUnmergedTree = true)
      .assertExists()
    composeTestRule
      .onNodeWithTag("following_verified_badge_${vynozaImposter.userId}", useUnmergedTree = true)
      .assertDoesNotExist()
  }

  @Test
  fun firestoreRules_blocksAllClientWritesToVerifiedOwnerField() {
    val candidates = listOf(File("../firestore.rules"), File("firestore.rules"))
    val rulesFile = candidates.firstOrNull { it.exists() }
      ?: error("firestore.rules not found from working directory ${File(".").absolutePath}")
    val text = rulesFile.readText()

    assertTrue(
      "isValidPublicProfile should type-check verifiedOwner as optional bool",
      text.contains("(!('verifiedOwner' in data) || data.verifiedOwner is bool)"),
    )

    val usersPublicStart = text.indexOf("match /users_public/{userId}")
    assertTrue("users_public rule block must exist", usersPublicStart >= 0)
    val usersPublicEnd = text.indexOf("allow delete:", usersPublicStart)
    val usersPublicBlock = text.substring(usersPublicStart, usersPublicEnd)

    val hasOnlyLines =
      usersPublicBlock.lines().filter { it.contains("hasOnly(") }
    assertTrue("users_public create/update must use strict hasOnly allowlists", hasOnlyLines.size >= 2)
    hasOnlyLines.forEach { line ->
      assertFalse(
        "Client allowlist must never include verifiedOwner: $line",
        line.contains("'verifiedOwner'") || line.contains("\"verifiedOwner\""),
      )
    }
  }

  @Test
  fun ownProfileScreen_showsAlignedBadgeImmediatelyBesideVynozaHandleOnlyWhenServerVerified() {
    val unverifiedOwnerHandle =
      UserPublicProfile(
        userId = "owner_uid_live_1",
        username = "vynoza",
        displayName = "VYNOZA",
        verifiedOwner = false,
      )
    val userRepo = FakeBadgeUserSource(mapOf(unverifiedOwnerHandle.userId to unverifiedOwnerHandle))
    val vm = ProfileViewModel(userRepo, FakeBadgeVideoSource(), unverifiedOwnerHandle.userId)

    composeTestRule.setContent {
      VynozaTheme {
        ProfileScreen(viewModel = vm, onSignOut = {})
      }
    }

    composeTestRule.waitForIdle()
    // Even with displayName "VYNOZA" and username "@vynoza", badge MUST stay hidden when unverified.
    composeTestRule.onNodeWithTag("profile_username", useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithTag("profile_verified_badge", useUnmergedTree = true).assertDoesNotExist()

    // Once the live Worker confirms LIBRARY_OWNER_UID matches this UID, the badge appears reactively beside @vynoza.
    composeTestRule.runOnIdle {
      userRepo.setServerVerifiedOwnerUid(unverifiedOwnerHandle.userId)
    }
    composeTestRule.waitForIdle()

    val usernameBounds =
      composeTestRule.onNodeWithTag("profile_username", useUnmergedTree = true).getUnclippedBoundsInRoot()
    val badgeNode =
      composeTestRule.onNodeWithTag("profile_verified_badge", useUnmergedTree = true).assertIsDisplayed()
    val badgeBounds = badgeNode.getUnclippedBoundsInRoot()

    assertTrue(
      "Badge must appear immediately to the right of @vynoza (usernameRight=${usernameBounds.right}, badgeLeft=${badgeBounds.left})",
      badgeBounds.left >= usernameBounds.right,
    )
    val usernameCenterY = (usernameBounds.top.value + usernameBounds.bottom.value) / 2f
    val badgeCenterY = (badgeBounds.top.value + badgeBounds.bottom.value) / 2f
    assertTrue(
      "Badge must align vertically with @vynoza (delta=${abs(badgeCenterY - usernameCenterY)}dp)",
      abs(badgeCenterY - usernameCenterY) <= 4f,
    )

    // Clearing server verification (e.g. sign-out or account switch) immediately hides the badge again.
    composeTestRule.runOnIdle {
      userRepo.setServerVerifiedOwnerUid(null)
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("profile_verified_badge", useUnmergedTree = true).assertDoesNotExist()
  }

  private class FakeBadgeUserSource(
    profiles: Map<String, UserPublicProfile>,
    private val followersByUser: Map<String, List<FollowerEdge>> = emptyMap(),
    private val followingByUser: Map<String, List<FollowEdge>> = emptyMap(),
  ) : VynozaUserSource {
    private val cachedFlow = MutableStateFlow(profiles)
    private val verifiedOwnerUidFlow = MutableStateFlow<String?>(null)

    override fun observeServerVerifiedOwnerUid(): StateFlow<String?> =
      verifiedOwnerUidFlow.asStateFlow()

    override fun setServerVerifiedOwnerUid(uid: String?) {
      val clean = uid?.trim()?.takeIf { it.isNotEmpty() }
      val prev = verifiedOwnerUidFlow.value
      verifiedOwnerUidFlow.value = clean
      val next = cachedFlow.value.toMutableMap()
      if (prev != null && prev in next) {
        next[prev] = next[prev]!!.copy(verifiedOwner = false)
      }
      if (clean != null && clean in next) {
        next[clean] = next[clean]!!.copy(verifiedOwner = true)
      }
      cachedFlow.value = next
    }

    override fun observePublicProfile(userId: String): Flow<UserPublicProfile?> =
      kotlinx.coroutines.flow.combine(cachedFlow, verifiedOwnerUidFlow) { map, verifiedUid ->
        val profile = map[userId] ?: return@combine null
        if (!verifiedUid.isNullOrBlank() && profile.userId == verifiedUid && !profile.verifiedOwner) {
          profile.copy(verifiedOwner = true)
        } else {
          profile
        }
      }

    override fun observeCachedProfiles(): StateFlow<Map<String, UserPublicProfile>> =
      cachedFlow.asStateFlow()

    override fun observeDiscoverCreators(): Flow<List<UserPublicProfile>> =
      flowOf(cachedFlow.value.values.toList())

    override fun observeFollowing(userId: String): Flow<List<FollowEdge>> =
      flowOf(followingByUser[userId].orEmpty())

    override fun observeUserFollowing(userId: String): Flow<List<FollowEdge>> =
      flowOf(followingByUser[userId].orEmpty())

    override fun observeFollowers(userId: String): Flow<List<FollowerEdge>> =
      flowOf(followersByUser[userId].orEmpty())

    override suspend fun updatePublicProfile(
      userId: String,
      displayName: String,
      username: String,
      bio: String,
    ): Result<Unit> = Result.success(Unit)

    override suspend fun followCreator(
      currentUserId: String,
      currentUsername: String,
      target: UserPublicProfile,
    ): Result<Unit> = Result.success(Unit)

    override suspend fun unfollowCreator(
      currentUserId: String,
      targetUserId: String,
    ): Result<Unit> = Result.success(Unit)
  }

  private class FakeBadgeVideoSource : VynozaVideoSource {
    override fun observePublicFeed(): Flow<List<VideoPost>> = flowOf(emptyList())
    override fun observeUserVideos(userId: String): Flow<List<VideoPost>> = flowOf(emptyList())
    override fun observeUserPublicVideos(userId: String, limit: Long): Flow<List<VideoPost>> =
      flowOf(emptyList())
    override fun observeLikedVideoIds(userId: String): Flow<Set<String>> = flowOf(emptySet())
    override suspend fun toggleVideoLike(
      userId: String,
      videoId: String,
      expectedCurrentlyLiked: Boolean?,
      actorUsername: String?,
    ): Result<Boolean> = Result.success(false)
    override fun observeVideoComments(videoId: String): Flow<List<VideoComment>> = flowOf(emptyList())
    override suspend fun addComment(userId: String, videoId: String, text: String): Result<VideoComment> =
      Result.failure(UnsupportedOperationException("unused"))
    override suspend fun deleteComment(userId: String, videoId: String, commentId: String): Result<Unit> =
      Result.success(Unit)
    override fun observeSavedVideoIds(userId: String): Flow<List<String>> = flowOf(emptyList())
    override suspend fun toggleVideoSave(
      userId: String,
      videoId: String,
      expectedCurrentlySaved: Boolean?,
    ): Result<Boolean> = Result.success(false)
    override suspend fun getVideoById(videoId: String): Result<VideoPost?> = Result.success(null)
  }
}
