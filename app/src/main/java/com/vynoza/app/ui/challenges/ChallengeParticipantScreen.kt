package com.vynoza.app.ui.challenges

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vynoza.app.core.challenges.VynozaChallengeEntryStatus
import com.vynoza.app.data.challenges.VynozaChallengesSource
import com.vynoza.app.data.repository.VynozaVideoSource
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import kotlinx.coroutines.launch

@Composable
fun ChallengeParticipantScreen(
  challengeId: String,
  currentUserId: String,
  challengesSource: VynozaChallengesSource,
  videoSource: VynozaVideoSource,
  onBack: () -> Unit,
  onCreateNewVideo: () -> Unit = {},
) {
  val scope = rememberCoroutineScope()
  val challenges by challengesSource.observeEnabledChallenges()
    .collectAsStateWithLifecycle(initialValue = emptyList())
  val ownEntry by challengesSource.observeMyEntry(challengeId)
    .collectAsStateWithLifecycle(initialValue = null)
  val approvedEntries by challengesSource.observeApprovedEntries(challengeId)
    .collectAsStateWithLifecycle(initialValue = emptyList())
  val ownVideos by videoSource.observeUserVideos(currentUserId)
    .collectAsStateWithLifecycle(initialValue = emptyList())
  val challenge = challenges.firstOrNull { it.id == challengeId }
  val eligibleVideos = ownVideos.filter {
    it.authorId == currentUserId &&
      it.status == "ready" &&
      it.visibility == "public" &&
      !it.moderationHidden &&
      it.id.isNotBlank()
  }
  var selectedVideoId by remember(challengeId) { mutableStateOf<String?>(null) }
  var caption by remember(challengeId) { mutableStateOf("") }
  var submitting by remember { mutableStateOf(false) }
  var message by remember { mutableStateOf<String?>(null) }

  Column(
    modifier = Modifier.fillMaxSize().background(VynozaObsidian).verticalScroll(rememberScrollState()).padding(18.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Icon(
        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
        contentDescription = "Back",
        tint = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.clickable(onClick = onBack).padding(8.dp),
      )
      Text("VYNOZA Challenge", style = MaterialTheme.typography.titleLarge)
    }

    if (challenge == null) {
      Text("This challenge is unavailable or has been closed.", color = MaterialTheme.colorScheme.onSurfaceVariant)
      return@Column
    }

    Text(challenge.title, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground)
    Text("${challenge.category} • ${challenge.cadence.replaceFirstChar { it.uppercase() }}", color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(challenge.description, color = MaterialTheme.colorScheme.onBackground)
    Text(
      "Open Upload: choose one of your own public, ready videos. Your entry will be reviewed by the VYNOZA team.",
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
      "Ends: ${challenge.endsAt?.toDate()?.let { java.text.DateFormat.getDateTimeInstance().format(it) } ?: "To be announced"}",
      style = MaterialTheme.typography.labelMedium,
    )

    Surface(
      color = VynozaSurfaceDeep,
      shape = RoundedCornerShape(14.dp),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Approved entries", style = MaterialTheme.typography.titleMedium)
        Text(
          "${approvedEntries.size} approved entr${if (approvedEntries.size == 1) "y" else "ies"}",
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (approvedEntries.isEmpty()) {
          Text(
            "Approved challenge entries will appear here after admin review.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        } else {
          approvedEntries.take(8).forEach { approved ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Text(
                approved.caption.ifBlank { "Approved challenge entry" },
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
              )
              Text(
                if (approved.winner) "🏆 VYNOZA Challenge Winner" else "Approved entry",
                style = MaterialTheme.typography.labelSmall,
                color = VynozaPurplePrimary,
              )
            }
          }
          if (approvedEntries.size > 8) {
            Text(
              "Showing 8 of ${approvedEntries.size} approved entries.",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }
    }

    if (challenge.mode == "in_app_only") {
      Text(
        "VYNOZA Originals is coming soon. Secure in-app recording verification is still being completed.",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    } else if (ownEntry != null) {
      Surface(
        color = VynozaSurfaceDeep,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text("Your entry", style = MaterialTheme.typography.titleMedium)
          Text(
            when (ownEntry?.status) {
              VynozaChallengeEntryStatus.APPROVED.wireValue -> "Approved"
              VynozaChallengeEntryStatus.REJECTED.wireValue -> "Not approved"
              else -> "Pending review"
            },
            color = VynozaPurplePrimary,
          )
          if (ownEntry?.caption?.isNotBlank() == true) Text(ownEntry!!.caption)
        }
      }
      Text("One entry per account is allowed for this challenge.", style = MaterialTheme.typography.bodySmall)
    } else {
      if (challenge.mode == "open_upload" && challenge.isAcceptingEntries(System.currentTimeMillis())) {
        Surface(
          color = VynozaSurfaceDeep,
          shape = RoundedCornerShape(14.dp),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Create a fresh entry", style = MaterialTheme.typography.titleMedium)
            Text(
              "Record a new video with the VYNOZA camera. After publishing it publicly, VYNOZA will submit it to this challenge for review.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
              onClick = onCreateNewVideo,
              modifier = Modifier.fillMaxWidth(),
            ) {
              Text("Record challenge video")
            }
          }
        }
      }
      Text("Or choose an existing eligible video", style = MaterialTheme.typography.titleMedium)
      if (eligibleVideos.isEmpty()) {
        Text(
          "You don't have an eligible video yet. Publish a public video first, then return here.",
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      } else {
        LazyColumn(
          modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp),
          contentPadding = PaddingValues(vertical = 4.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          items(eligibleVideos, key = { it.id }) { video ->
            val selected = selectedVideoId == video.id
            Surface(
              modifier = Modifier.fillMaxWidth().clickable { selectedVideoId = video.id },
              shape = RoundedCornerShape(12.dp),
              color = VynozaSurfaceDeep,
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Column(Modifier.weight(1f)) {
                  Text(video.caption.ifBlank { "Your video" }, maxLines = 2)
                  Text("Public • Ready", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (selected) Icon(Icons.Rounded.CheckCircle, contentDescription = "Selected", tint = VynozaPurplePrimary)
              }
            }
          }
        }
      }
      OutlinedTextField(
        value = caption,
        onValueChange = { if (it.length <= 500) caption = it },
        modifier = Modifier.fillMaxWidth(),
        label = { Text("Challenge caption (optional)") },
        supportingText = { Text("${caption.length}/500") },
        minLines = 2,
      )
      if (message != null) Text(message!!, color = MaterialTheme.colorScheme.error)
      Button(
        onClick = {
          val videoId = selectedVideoId ?: return@Button
          submitting = true
          message = null
          scope.launch {
            challengesSource.submitEntry(challengeId, videoId, caption)
              .onSuccess { message = "Entry submitted. It is now pending review." }
              .onFailure { message = it.localizedMessage ?: "Couldn't submit your entry. Please try again." }
            submitting = false
          }
        },
        enabled = selectedVideoId != null && !submitting && challenge.isAcceptingEntries(System.currentTimeMillis()),
        modifier = Modifier.fillMaxWidth(),
      ) {
        if (submitting) CircularProgressIndicator()
        else Text("Submit challenge entry")
      }
      if (!challenge.isAcceptingEntries(System.currentTimeMillis())) {
        Text("Entries are not being accepted right now.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
  }
}
