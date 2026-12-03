package com.vynoza.app.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ContactSupport
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.vynoza.app.BuildConfig
import com.vynoza.app.R
import com.vynoza.app.data.update.GitHubAppUpdateRepository
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSuccess
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReportProblemDialog(
  versionName: String,
  versionCode: Int,
  onDismiss: () -> Unit,
) {
  val context = LocalContext.current
  val categories = listOf("Playback", "Upload & Editor", "Account & Login", "Notifications", "Privacy & Safety")
  var selectedCategory by remember { mutableStateOf(categories.first()) }
  var details by remember { mutableStateOf("") }
  var includeDiagnostics by remember { mutableStateOf(true) }
  var feedback by remember { mutableStateOf<String?>(null) }

  fun buildReportText(): String =
    buildString {
      appendLine("VYNOZA Issue Report")
      appendLine("Category: $selectedCategory")
      appendLine("Details: ${details.trim().ifBlank { "(No additional description provided)" }}")
      if (includeDiagnostics) {
        appendLine()
        appendLine("Diagnostics:")
        appendLine("App: v$versionName (Build $versionCode)")
        appendLine("Package: ${BuildConfig.APPLICATION_ID}")
        appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
      }
    }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VynozaSurfaceElevated,
    modifier = Modifier.testTag("report_problem_dialog"),
    icon = {
      Icon(Icons.Rounded.BugReport, contentDescription = null, tint = VynozaLavenderSoft)
    },
    title = { Text(stringResource(R.string.settings_report_problem_title), color = MaterialTheme.colorScheme.onSurface) },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          categories.forEach { category ->
            FilterChip(
              selected = selectedCategory == category,
              onClick = { selectedCategory = category },
              label = { Text(category) },
            )
          }
        }

        OutlinedTextField(
          value = details,
          onValueChange = { details = it.take(1000) },
          label = { Text("Describe what happened") },
          minLines = 3,
          maxLines = 5,
          colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = VynozaSurfaceDeep,
            unfocusedContainerColor = VynozaSurfaceDeep,
            focusedBorderColor = VynozaPurplePrimary,
            unfocusedBorderColor = VynozaBorderSubtle,
          ),
          modifier = Modifier.fillMaxWidth().testTag("report_problem_input"),
        )

        Surface(
          shape = RoundedCornerShape(12.dp),
          color = VynozaSurfaceDeep,
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = "Include device diagnostics",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurface,
              modifier = Modifier.weight(1f),
            )
            Switch(checked = includeDiagnostics, onCheckedChange = { includeDiagnostics = it })
          }
        }

        OutlinedButton(
          onClick = {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText("VYNOZA Problem Report", buildReportText()))
            feedback = "Problem report copied to clipboard."
          },
          shape = RoundedCornerShape(12.dp),
          modifier = Modifier.fillMaxWidth().height(48.dp).testTag("report_problem_copy_button"),
        ) {
          Text("Copy Report")
        }

        Button(
          onClick = {
            val shareIntent =
              Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "VYNOZA Issue: $selectedCategory")
                putExtra(Intent.EXTRA_TEXT, buildReportText())
              }
            val chooser = Intent.createChooser(shareIntent, "Share Issue Report").apply {
              addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val opened = runCatching { context.startActivity(chooser) }.isSuccess
            if (!opened) {
              feedback = "Unable to open share sheet. Use Copy Report instead."
            }
          },
          colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
          shape = RoundedCornerShape(12.dp),
          modifier = Modifier.fillMaxWidth().height(48.dp).testTag("report_problem_share_button"),
        ) {
          Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.size(8.dp))
          Text("Share Issue Report")
        }

        if (!feedback.isNullOrBlank()) {
          Text(
            text = feedback!!,
            style = MaterialTheme.typography.bodySmall,
            color = VynozaSuccess,
            modifier = Modifier.testTag("report_problem_feedback"),
          )
        }
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) }
    },
  )
}

@Composable
internal fun ContactUsDialog(onDismiss: () -> Unit) {
  val context = LocalContext.current
  var actionNotice by remember { mutableStateOf<String?>(null) }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VynozaSurfaceElevated,
    modifier = Modifier.testTag("contact_us_dialog"),
    icon = {
      Icon(Icons.AutoMirrored.Rounded.ContactSupport, contentDescription = null, tint = VynozaLavenderSoft)
    },
    title = { Text(stringResource(R.string.settings_contact_us_title), color = MaterialTheme.colorScheme.onSurface) },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Surface(
          shape = RoundedCornerShape(14.dp),
          color = VynozaSurfaceDeep,
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
              text = "Official Support Channel (Owner-Configurable)",
              style = MaterialTheme.typography.labelLarge,
              color = VynozaLavenderSoft,
            )
            Text(
              text = "Direct support email, phone, and mailing details are intentionally left unconfigured here and must be set by the VYNOZA app owner prior to public release.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurface,
            )
          }
        }

        Button(
          onClick = {
            val intent =
              Intent(
                Intent.ACTION_VIEW,
                Uri.parse("${GitHubAppUpdateRepository.GITHUB_REPO_WEB_URL}/issues"),
              ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            val started = runCatching { context.startActivity(intent) }.isSuccess
            if (!started) {
              actionNotice = "Visit ${GitHubAppUpdateRepository.GITHUB_REPO_WEB_URL}/issues"
            }
          },
          colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
          shape = RoundedCornerShape(12.dp),
          modifier = Modifier.fillMaxWidth().height(48.dp).testTag("contact_us_github_button"),
        ) {
          Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.size(8.dp))
          Text("Open GitHub Issue Tracker")
        }

        if (!actionNotice.isNullOrBlank()) {
          Text(
            text = actionNotice!!,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) }
    },
  )
}

@Composable
internal fun LegalDocumentsDialog(onDismiss: () -> Unit) {
  var showTerms by remember { mutableStateOf(false) }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VynozaSurfaceElevated,
    modifier = Modifier.testTag("legal_documents_dialog"),
    icon = {
      Icon(Icons.Rounded.Gavel, contentDescription = null, tint = VynozaLavenderSoft)
    },
    title = { Text(stringResource(R.string.settings_legal_title), color = MaterialTheme.colorScheme.onSurface) },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          FilterChip(
            selected = !showTerms,
            onClick = { showTerms = false },
            label = { Text("Privacy Policy") },
          )
          FilterChip(
            selected = showTerms,
            onClick = { showTerms = true },
            label = { Text("Terms of Service") },
          )
        }

        Surface(
          shape = RoundedCornerShape(14.dp),
          color = VynozaSurfaceDeep,
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!showTerms) {
              Text(
                text = "Privacy Policy Summary",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
              )
              Text(
                text = "• Private account records (email, phone number, date of birth), device sessions, notification tokens, and blocked accounts are scoped strictly to your signed-in account via Firestore security rules.\n" +
                  "• Security alerts record device model and coarse server-inferred region without storing raw IP addresses.\n" +
                  "• You can edit or permanently delete your posts, update your profile photo, toggle account privacy, and revoke devices at any time.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            } else {
              Text(
                text = "Terms of Service Summary",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
              )
              Text(
                text = "• Creators are responsible for the legality, safety, and licensing of uploaded videos and captions.\n" +
                  "• Only verified permissive Audius tracks may be mixed inside VYNOZA exports.\n" +
                  "• Abusive, unauthorized, or fraudulent activity may result in content removal or session revocation.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }

        Surface(
          shape = RoundedCornerShape(14.dp),
          color = VynozaSurfaceDeep,
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
              text = "Hosted Legal URLs (Owner-Configurable)",
              style = MaterialTheme.typography.labelLarge,
              color = VynozaLavenderSoft,
            )
            Text(
              text = "Publicly hosted Privacy Policy and Terms of Service URLs must be configured by the VYNOZA owner prior to Google Play publication.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) }
    },
  )
}
