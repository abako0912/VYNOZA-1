package com.vynoza.app.ui.auth

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.vynoza.app.R
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSurfaceElevated

@Composable
fun VynozaAuthPromptDialog(
  onDismiss: () -> Unit,
  onSignInClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Dialog(onDismissRequest = onDismiss) {
    Surface(
      modifier = modifier.testTag("auth_prompt_dialog"),
      shape = RoundedCornerShape(24.dp),
      color = VynozaSurfaceElevated,
      border = BorderStroke(1.dp, VynozaBorderSubtle),
    ) {
      Column(
        modifier = Modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        Surface(
          shape = RoundedCornerShape(16.dp),
          color = VynozaPurplePrimary.copy(alpha = 0.2f),
          modifier = Modifier.size(56.dp),
        ) {
          Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
          ) {
            Icon(
              imageVector = Icons.Rounded.Lock,
              contentDescription = null,
              tint = VynozaPurplePrimary,
              modifier = Modifier.size(28.dp),
            )
          }
        }

        Text(
          text = stringResource(R.string.auth_prompt_title),
          style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
          color = MaterialTheme.colorScheme.onSurface,
        )

        Text(
          text = stringResource(R.string.auth_prompt_message),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Column(
          modifier = Modifier.fillMaxWidth(),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Button(
            onClick = {
              onDismiss()
              onSignInClick()
            },
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
              containerColor = VynozaPurplePrimary,
              contentColor = Color.White,
            ),
            modifier = Modifier.fillMaxWidth().testTag("auth_prompt_signin_button"),
          ) {
            Text(stringResource(R.string.auth_prompt_signin), style = MaterialTheme.typography.titleMedium)
          }

          TextButton(
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth().testTag("auth_prompt_cancel_button"),
          ) {
            Text(stringResource(R.string.auth_prompt_cancel), color = VynozaLavenderSoft, style = MaterialTheme.typography.titleMedium)
          }
        }
      }
    }
  }
}
