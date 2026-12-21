package com.vynoza.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.vynoza.app.R
import com.vynoza.app.data.moderation.ReportReason
import com.vynoza.app.data.moderation.ReportTargetType
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaError
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated

@Composable
fun ReportContentDialog(
  targetType: ReportTargetType,
  targetLabel: String,
  isSubmitting: Boolean,
  errorMessage: String? = null,
  onSubmit: (reason: ReportReason, details: String) -> Unit,
  onDismiss: () -> Unit,
) {
  val focusManager = LocalFocusManager.current
  var selectedReason by remember { mutableStateOf(ReportReason.SPAM) }
  var details by remember { mutableStateOf("") }

  AlertDialog(
    onDismissRequest = {
      if (!isSubmitting) {
        focusManager.clearFocus()
        onDismiss()
      }
    },
    containerColor = VynozaSurfaceElevated,
    modifier = Modifier.testTag("report_content_dialog"),
    icon = {
      Icon(
        imageVector = Icons.Rounded.Flag,
        contentDescription = null,
        tint = VynozaError,
      )
    },
    title = {
      Text(
        text =
          if (targetType == ReportTargetType.VIDEO) {
            stringResource(R.string.report_video_title)
          } else {
            stringResource(R.string.report_account_title)
          },
        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.onSurface,
      )
    },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Text(
          text = stringResource(R.string.report_target_subtitle, targetLabel),
          style = MaterialTheme.typography.bodySmall,
          color = VynozaLavenderSoft,
        )

        ReportReason.entries.forEach { reason ->
          val isSelected = selectedReason == reason
          Surface(
            shape = RoundedCornerShape(12.dp),
            color = if (isSelected) VynozaPurplePrimary.copy(alpha = 0.2f) else VynozaSurfaceDeep,
            border = BorderStroke(
              1.dp,
              if (isSelected) VynozaPurplePrimary else VynozaBorderSubtle,
            ),
            modifier =
              Modifier
                .fillMaxWidth()
                .clickable(enabled = !isSubmitting) { selectedReason = reason }
                .testTag("report_reason_${reason.name.lowercase()}"),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              RadioButton(
                selected = isSelected,
                onClick = { if (!isSubmitting) selectedReason = reason },
                colors = RadioButtonDefaults.colors(
                  selectedColor = VynozaPurplePrimary,
                  unselectedColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
              )
              Text(
                text = reason.wireValue,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
              )
            }
          }
        }

        Spacer(modifier = Modifier.height(4.dp))

        OutlinedTextField(
          value = details,
          onValueChange = { if (it.length <= 500) details = it },
          enabled = !isSubmitting,
          label = { Text(stringResource(R.string.report_details_label)) },
          placeholder = { Text(stringResource(R.string.report_details_placeholder)) },
          supportingText = { Text("${details.length}/500") },
          maxLines = 3,
          modifier = Modifier.fillMaxWidth().testTag("report_details_input"),
        )

        if (!errorMessage.isNullOrBlank()) {
          Text(
            text = errorMessage,
            style = MaterialTheme.typography.bodySmall,
            color = VynozaError,
            modifier = Modifier.testTag("report_error_message"),
          )
        }
      }
    },
    confirmButton = {
      Button(
        onClick = {
          focusManager.clearFocus()
          onSubmit(selectedReason, details.trim())
        },
        enabled = !isSubmitting,
        colors = ButtonDefaults.buttonColors(containerColor = VynozaError),
        modifier = Modifier.height(48.dp).testTag("report_submit_button"),
      ) {
        if (isSubmitting) {
          CircularProgressIndicator(
            modifier = Modifier.size(18.dp),
            strokeWidth = 2.dp,
            color = MaterialTheme.colorScheme.onError,
          )
        } else {
          Text(stringResource(R.string.report_submit_button))
        }
      }
    },
    dismissButton = {
      TextButton(
        onClick = {
          focusManager.clearFocus()
          onDismiss()
        },
        enabled = !isSubmitting,
        modifier = Modifier.height(48.dp).testTag("report_cancel_button"),
      ) {
        Text(stringResource(R.string.profile_cancel))
      }
    },
  )
}
