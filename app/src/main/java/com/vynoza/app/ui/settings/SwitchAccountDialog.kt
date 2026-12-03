package com.vynoza.app.ui.settings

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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.SwitchAccount
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.vynoza.app.R
import com.vynoza.app.data.preferences.SavedAccountSummary
import com.vynoza.app.ui.components.VynozaCreatorAvatar
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSuccess
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated

@Composable
internal fun SwitchAccountDialog(
  savedAccounts: List<SavedAccountSummary>,
  currentUserId: String?,
  onSelectSavedAccount: (SavedAccountSummary) -> Unit,
  onRemoveSavedAccount: (String) -> Unit,
  onSignInWithAnotherAccount: () -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VynozaSurfaceElevated,
    modifier = Modifier.testTag("switch_account_dialog"),
    icon = {
      Icon(Icons.Rounded.SwitchAccount, contentDescription = null, tint = VynozaLavenderSoft)
    },
    title = {
      Text(
        text = stringResource(R.string.settings_switch_account_title),
        color = MaterialTheme.colorScheme.onSurface,
      )
    },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text(
          text = "Select a previously used account on this device to prefill its email on sign-in. Passwords are never stored locally.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        savedAccounts.forEach { account ->
          val isCurrent = !currentUserId.isNullOrBlank() && account.uid == currentUserId
          Surface(
            shape = RoundedCornerShape(14.dp),
            color = VynozaSurfaceDeep,
            border = BorderStroke(1.dp, if (isCurrent) VynozaPurplePrimary else VynozaBorderSubtle),
            modifier =
              Modifier
                .fillMaxWidth()
                .clickable(enabled = !isCurrent) { onSelectSavedAccount(account) }
                .testTag("saved_account_row_${account.uid}"),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
              horizontalArrangement = Arrangement.spacedBy(10.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              VynozaCreatorAvatar(
                displayName = account.displayName.ifBlank { account.username },
                avatarUrl = account.avatarUrl,
                size = 40.dp,
              )
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = account.displayName.ifBlank { "@${account.username}" },
                  style = MaterialTheme.typography.titleSmall,
                  color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                  text = account.email,
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              if (isCurrent) {
                Text(
                  text = "Active",
                  style = MaterialTheme.typography.labelSmall,
                  color = VynozaSuccess,
                )
              } else {
                IconButton(
                  onClick = { onRemoveSavedAccount(account.uid) },
                  modifier = Modifier.size(48.dp).testTag("remove_saved_account_${account.uid}"),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Remove saved account",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
              }
            }
          }
        }

        Button(
          onClick = onSignInWithAnotherAccount,
          colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
          shape = RoundedCornerShape(12.dp),
          modifier = Modifier.fillMaxWidth().height(48.dp).testTag("switch_to_new_account_button"),
        ) {
          Icon(Icons.Rounded.PersonAdd, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.size(8.dp))
          Text("Sign in with another account")
        }
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) }
    },
  )
}
