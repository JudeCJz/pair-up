@file:OptIn(ExperimentalLayoutApi::class)

package com.pcremote.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.pcremote.app.actions.DeviceAuth
import com.pcremote.app.actions.UnlockActivity
import com.pcremote.app.data.SecretStore
import com.pcremote.app.net.LinkState
import com.pcremote.app.net.Proto
import com.pcremote.app.ui.Note
import com.pcremote.app.ui.SectionTitle
import com.pcremote.app.ui.app
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** v1.4 A Settings sections (called from SettingsScreen's `// v1.4 A settings` block). */
@Composable
fun V14aSettings() {
  LockScreenSection()
  AppLockSection()
}

/** Same row as SettingsScreen's private SwitchSetting: the whole row toggles. */
@Composable
private fun Toggle(title: String, subtitle: String?, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
  ListItem(
    headlineContent = { Text(title) },
    supportingContent = subtitle?.let { { Text(it) } },
    trailingContent = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
    modifier = Modifier.fillMaxWidth().toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
  )
}

@Composable
private fun LockScreenSection() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val inset = Modifier.padding(horizontal = 16.dp)
  val state by app.conn.state.collectAsState()
  val caps by app.conn.caps.collectAsState()
  val askAuth by app.prefs.unlockAskAuth.collectAsState()
  var hasSecret by remember { mutableStateOf(SecretStore.has()) }
  var editing by remember { mutableStateOf(false) }
  val phoneLocked = remember { DeviceAuth.available(context) }
  // Only trust the bit while connected; older PCs never set it.
  val notSetUp = state is LinkState.Online && caps and Proto.CAP_UNLOCK == 0

  SectionTitle("Lock screen", inset)
  if (notSetUp) {
    Text("Not set up on the PC yet", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = inset)
  }
  ListItem(
    headlineContent = { Text("PC PIN or password") },
    supportingContent = { Text(if (hasSecret) "Saved, encrypted on this phone" else "Not set. Unlock PC types it on the PC's lock screen.") },
  )
  FlowRow(inset, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    OutlinedButton(onClick = { editing = true }) { Text(if (hasSecret) "Change" else "Set") }
    if (hasSecret) {
      OutlinedButton(onClick = { context.startActivity(UnlockActivity.intent(context)) }) { Text("Unlock PC now") }
      TextButton(onClick = { SecretStore.clear(); hasSecret = false }) { Text("Clear", color = MaterialTheme.colorScheme.error) }
    }
  }
  Toggle(
    "Ask for fingerprint first",
    if (phoneLocked) "Or the phone's screen lock" else "This phone has no screen lock, so it can't ask",
    askAuth,
  ) { app.prefs.setUnlockAskAuth(it) }
  Column(inset, verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Note("Once, on the PC: right-click the tray icon, \"Set up lock screen control…\".")
    Note("Unlock PC presses Enter on the PC, types this PIN or password, then presses Enter again.")
    Note("With lock screen control set up, the touchpad and keyboard also work on the lock screen, and on the sign-in screen right after the PC starts. Keep this app open and it connects by itself.")
  }

  if (editing) {
    SecretDialog(
      onDismiss = { editing = false },
      onSave = { secret ->
        scope.launch {
          // Keystore work can take a moment the first time (key generation): keep it off the main thread.
          val ok = withContext(Dispatchers.IO) { SecretStore.save(secret) }
          hasSecret = SecretStore.has()
          editing = false
          Toast.makeText(context, if (ok) "Saved" else "Couldn't save it on this phone", Toast.LENGTH_SHORT).show()
        }
      },
    )
  }
}

@Composable
private fun SecretDialog(onDismiss: () -> Unit, onSave: (String) -> Unit) {
  var text by remember { mutableStateOf("") }
  var show by remember { mutableStateOf(false) }
  val tooLong = text.toByteArray(Charsets.UTF_8).size > 128
  AlertDialog(
    onDismissRequest = {},
    title = { Text("PC PIN or password") },
    text = {
      Column {
        OutlinedTextField(
          value = text,
          onValueChange = { text = it.replace("\n", "") },
          label = { Text("Windows sign-in PIN or password") },
          singleLine = true,
          visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
          trailingIcon = {
            IconButton(onClick = { show = !show }) {
              Icon(if (show) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, if (show) "Hide" else "Show")
            }
          },
          isError = tooLong,
          modifier = Modifier.fillMaxWidth(),
        )
        Note(if (tooLong) "Too long (128 bytes at most)." else "Stored encrypted with this phone's keystore. Never sent anywhere except to your paired PC, encrypted.")
      }
    },
    confirmButton = { Button(onClick = { onSave(text) }, enabled = text.isNotEmpty() && !tooLong) { Text("Save") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}

@Composable
private fun AppLockSection() {
  val context = LocalContext.current
  val inset = Modifier.padding(horizontal = 16.dp)
  val on by app.prefs.appLock.collectAsState()
  var noLock by remember { mutableStateOf(false) }

  SectionTitle("App lock", inset)
  Toggle("Lock the app", "Fingerprint or screen lock when you open PC Remote, and after 30 s away", on) { v ->
    // Without a phone screen lock there is nothing to check against: never lock the user out.
    if (v && !DeviceAuth.available(context)) noLock = true else app.prefs.setAppLock(v)
  }
  if (noLock) {
    AlertDialog(
      onDismissRequest = { noLock = false },
      title = { Text("Set a screen lock first") },
      text = { Text("This phone has no PIN, pattern or password, so PC Remote can't check it's you. Add a screen lock in the phone's Settings, Security, then turn this on.") },
      confirmButton = { TextButton(onClick = { noLock = false }) { Text("OK") } },
    )
  }
}
