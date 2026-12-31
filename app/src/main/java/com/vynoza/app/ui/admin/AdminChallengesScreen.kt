package com.vynoza.app.ui.admin

import android.app.DatePickerDialog
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.weight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import coil.compose.AsyncImage
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.toObject
import com.vynoza.app.R
import com.vynoza.app.ui.components.resolveCloudinaryThumbnailUrl
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoPost
import kotlinx.coroutines.tasks.await
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vynoza.app.core.challenges.VynozaChallenge
import com.vynoza.app.core.challenges.VynozaChallengeCadence
import com.vynoza.app.core.challenges.VynozaChallengeEntryStatus
import com.vynoza.app.core.challenges.VynozaChallengeMode
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

@Composable
fun AdminChallengesScreen(
  viewModel: AdminChallengesViewModel,
  onBack: () -> Unit,
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val entryDetails = remember { mutableStateMapOf<String, Pair<UserPublicProfile?, VideoPost?>>() }
  LaunchedEffect(state.entries) {
    val databaseId = context.getString(R.string.firestore_database_id)
    val db = FirebaseFirestore.getInstance(databaseId)
    state.entries.forEach { entry ->
      if (!entryDetails.containsKey(entry.id)) {
        val profile = runCatching {
          db.collection("users_public").document(entry.userId).get().await()
            .takeIf { it.exists() }?.toObject<UserPublicProfile>()
        }.getOrNull()
        val video = runCatching {
          db.collection("videos").document(entry.videoId).get().await()
            .takeIf { it.exists() }?.toObject<VideoPost>()
        }.getOrNull()
        entryDetails[entry.id] = profile to video
      }
    }
  }
  Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Row {
          IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
          Column {
            Text("VYNOZA Challenges", style = MaterialTheme.typography.titleLarge)
            Text("Create, schedule and moderate official challenges", style = MaterialTheme.typography.bodySmall)
          }
        }
        IconButton(onClick = viewModel::refresh) { Icon(Icons.Rounded.Refresh, contentDescription = "Refresh") }
      }
      Button(onClick = viewModel::newChallenge, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Rounded.Add, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text("Create challenge")
      }
      state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
      state.message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }

      if (state.selectedChallengeId != null) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Text("Challenge entries", style = MaterialTheme.typography.titleMedium)
          TextButton(onClick = viewModel::hideEntries) { Text("Back to challenges") }
        }
        if (state.entries.isEmpty()) Text("No entries yet.")
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          items(state.entries, key = { it.id }) { entry ->
            Card {
              Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val details = entryDetails[entry.id]
                val profile = details?.first
                val video = details?.second
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                  AsyncImage(
                    model = profile?.avatarUrl,
                    contentDescription = "Creator profile photo",
                    modifier = Modifier.size(48.dp).clip(CircleShape),
                    contentScale = ContentScale.Crop,
                  )
                  Column(Modifier.weight(1f)) {
                    Text(
                      profile?.displayName?.takeIf { it.isNotBlank() }
                        ?: video?.authorUsername?.takeIf { it.isNotBlank() }
                        ?: "VYNOZA creator",
                      style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                      profile?.username?.takeIf { it.isNotBlank() }?.let { "@$it" }
                        ?: video?.authorUsername?.takeIf { it.isNotBlank() }?.let { "@$it" }
                        ?: "Creator profile unavailable",
                      style = MaterialTheme.typography.bodySmall,
                    )
                  }
                  Text(entry.status.uppercase(), style = MaterialTheme.typography.labelMedium,
                    color = when (entry.status) {
                      VynozaChallengeEntryStatus.APPROVED.wireValue -> MaterialTheme.colorScheme.primary
                      VynozaChallengeEntryStatus.REJECTED.wireValue -> MaterialTheme.colorScheme.error
                      else -> MaterialTheme.colorScheme.tertiary
                    })
                }
                if (video != null) {
                  Text(video.caption.ifBlank { entry.caption }.ifBlank { "No caption" },
                    style = MaterialTheme.typography.bodyMedium)
                  resolveCloudinaryThumbnailUrl(video.playbackUrl)?.let { thumbnail ->
                    AsyncImage(
                      model = thumbnail,
                      contentDescription = "Submitted challenge video preview",
                      modifier = Modifier.fillMaxWidth().height(170.dp),
                      contentScale = ContentScale.Crop,
                    )
                  }
                  AssistChip(
                    onClick = {
                      val url = video.playbackUrl?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                      if (url != null) {
                        runCatching {
                          context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                            setDataAndType(Uri.parse(url), "video/*")
                          })
                        }
                      }
                    },
                    enabled = !video.playbackUrl.isNullOrBlank(),
                    label = { Text(if (video.playbackUrl.isNullOrBlank()) "Video unavailable" else "▶  Watch submitted video") },
                  )
                } else {
                  Text("Loading video details…", style = MaterialTheme.typography.bodySmall)
                }
                if (entry.caption.isNotBlank() && entry.caption != video?.caption) {
                  Text("Challenge note: ${entry.caption}", style = MaterialTheme.typography.bodySmall)
                }
                if (entry.winner) {
                  Text("CHALLENGE WINNER", color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelLarge)
                }
                if (entry.status == VynozaChallengeEntryStatus.PENDING.wireValue) {
                  Row {
                    TextButton(onClick = { viewModel.review(entry, true) }) { Text("Approve") }
                    TextButton(onClick = { viewModel.review(entry, false) }) { Text("Reject") }
                  }
                } else if (entry.status == VynozaChallengeEntryStatus.APPROVED.wireValue) {
                  TextButton(
                    onClick = { viewModel.selectWinner(entry) },
                    enabled = !entry.winner,
                  ) { Text(if (entry.winner) "Selected winner" else "Select as winner") }
                }
              }
            }
          }
        }
      } else if (state.loading) {
        CircularProgressIndicator()
      } else {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          items(state.challenges, key = { it.id }) { challenge ->
            AdminChallengeCard(
              challenge = challenge,
              onEdit = { viewModel.edit(challenge) },
              onToggle = { viewModel.toggle(challenge, it) },
              onClose = { viewModel.closeChallenge(challenge) },
              onEntries = { viewModel.showEntries(challenge) },
            )
          }
          if (state.challenges.isEmpty()) item { Text("No challenges yet. Create the first official VYNOZA challenge.") }
        }
      }
    }
  }

  state.form?.let { form ->
    AlertDialog(
      onDismissRequest = viewModel::closeForm,
      title = { Text(if (form.editing) "Edit challenge" else "Create challenge") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedTextField(value = form.id, onValueChange = { viewModel.updateForm(form.copy(id = it)) }, label = { Text("Challenge ID") }, singleLine = true)
          OutlinedTextField(value = form.title, onValueChange = { viewModel.updateForm(form.copy(title = it)) }, label = { Text("Title") }, singleLine = true)
          OutlinedTextField(value = form.description, onValueChange = { viewModel.updateForm(form.copy(description = it)) }, label = { Text("Description") }, minLines = 2)
          OutlinedTextField(value = form.category, onValueChange = { viewModel.updateForm(form.copy(category = it)) }, label = { Text("Category") }, singleLine = true)
          Text("Challenge type")
          Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = form.mode == VynozaChallengeMode.IN_APP_ONLY.wireValue, onClick = {}, enabled = false, label = { Text("VYNOZA Originals • Coming soon") })
            FilterChip(selected = form.mode == VynozaChallengeMode.OPEN_UPLOAD.wireValue, onClick = { viewModel.updateForm(form.copy(mode = VynozaChallengeMode.OPEN_UPLOAD.wireValue)) }, label = { Text("Open upload") })
          }
          Text("Frequency")
          Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            VynozaChallengeCadence.entries.forEach { cadence ->
              FilterChip(selected = form.cadence == cadence.wireValue, onClick = { viewModel.updateForm(form.copy(cadence = cadence.wireValue)) }, label = { Text(cadence.name.lowercase().replaceFirstChar { it.uppercase() }) })
            }
          }
          Text("Start: ${DateFormat.getDateTimeInstance().format(Date(form.startsAtMs))}")
          Button(onClick = {
            val cal = Calendar.getInstance().apply { timeInMillis = form.startsAtMs }
            DatePickerDialog(context, { _, year, month, day ->
              cal.set(year, month, day)
              viewModel.updateForm(form.copy(startsAtMs = cal.timeInMillis))
            }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
          }) { Text("Choose start date") }
          Text("End: ${DateFormat.getDateTimeInstance().format(Date(form.endsAtMs))}")
          Button(onClick = {
            val cal = Calendar.getInstance().apply { timeInMillis = form.endsAtMs }
            DatePickerDialog(context, { _, year, month, day ->
              cal.set(year, month, day, 23, 59, 59)
              viewModel.updateForm(form.copy(endsAtMs = cal.timeInMillis))
            }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
          }) { Text("Choose end date") }
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Activate after saving")
            Switch(checked = form.enabled, onCheckedChange = { enabled ->
              viewModel.updateForm(form.copy(enabled = enabled, status = if (enabled) "active" else "upcoming"))
            })
          }
          Text("Open Upload is available now. VYNOZA Originals will unlock after secure camera-origin verification is implemented. New challenges are disabled by default; activate only when ready.", style = MaterialTheme.typography.bodySmall)
        }
      },
      confirmButton = { TextButton(enabled = !state.saving, onClick = viewModel::save) { Text(if (state.saving) "Saving…" else "Save") } },
      dismissButton = { TextButton(onClick = viewModel::closeForm) { Text("Cancel") } },
    )
  }
}

@Composable
private fun AdminChallengeCard(
  challenge: VynozaChallenge,
  onEdit: () -> Unit,
  onToggle: (Boolean) -> Unit,
  onClose: () -> Unit,
  onEntries: () -> Unit,
) {
  Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text(challenge.title, style = MaterialTheme.typography.titleMedium)
      Text("${challenge.category} • ${challenge.cadence} • ${challenge.mode.replace('_', ' ')}", style = MaterialTheme.typography.bodySmall)
      Text("${challenge.status.uppercase()} • ${DateFormat.getDateTimeInstance().format(challenge.startsAt?.toDate() ?: Date())} – ${DateFormat.getDateTimeInstance().format(challenge.endsAt?.toDate() ?: Date())}", style = MaterialTheme.typography.bodySmall)
      Text(challenge.description, style = MaterialTheme.typography.bodyMedium)
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Enabled")
        Switch(checked = challenge.enabled, onCheckedChange = onToggle)
      }
      Row {
        TextButton(onClick = onEdit) { Text("Edit") }
        TextButton(onClick = onEntries) { Text("Entries") }
        TextButton(onClick = onClose, enabled = challenge.status != "closed") { Text("Close") }
      }
    }
  }
}
