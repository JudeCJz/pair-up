package com.pairup.app.ui.screens

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.pairup.app.MainActivity
import com.pairup.app.actions.DeviceAuth
import com.pairup.app.ui.app

/** Security settings (App lock & PC unlock). */
@Composable
fun V14aSettings() {
  AppLockSection()
  HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp))
  PcUnlockSection()
}

@Composable
private fun AppLockSection() {
  val context = LocalContext.current
  val on by app.prefs.appLock.collectAsState()
  var noLock by remember { mutableStateOf(false) }

  ListItem(
    headlineContent = { Text("App lock") },
    supportingContent = { Text("Fingerprint or screen lock when opening Pair Up, and after 30 s away") },
    trailingContent = { Switch(checked = on, onCheckedChange = null) },
    modifier = Modifier
      .fillMaxWidth()
      .padding(vertical = 2.dp)
      .toggleable(value = on, role = Role.Switch) { v ->
        if (v && !DeviceAuth.available(context)) noLock = true else app.prefs.setAppLock(v)
      },
  )
  if (noLock) {
    AlertDialog(
      onDismissRequest = { noLock = false },
      title = { Text("Set a screen lock first") },
      text = { Text("This phone has no PIN, pattern or password, so Pair Up can't check it's you. Add a screen lock in the phone's Settings, Security, then turn this on.") },
      confirmButton = { TextButton(onClick = { noLock = false }) { Text("OK") } },
    )
  }
}

@Composable
private fun PcUnlockSection() {
  val context = LocalContext.current
  val activity = LocalActivity.current as? MainActivity
  val pc by app.prefs.pc.collectAsState()
  val hasSecret by app.prefs.unlockSecretSet.collectAsState()
  var showPinDialog by remember { mutableStateOf(false) }
  var noLock by remember { mutableStateOf(false) }

  val statusText = when {
    pc == null -> "Pair a PC first"
    !DeviceAuth.available(context) -> "Requires a phone screen lock"
    hasSecret -> "Saved for ${pc!!.name} (tap to change or clear)"
    else -> "Not set up — tap to save Windows PIN or password"
  }

  ListItem(
    headlineContent = { Text("Unlock PC with fingerprint") },
    supportingContent = { Text(statusText) },
    modifier = Modifier
      .fillMaxWidth()
      .padding(vertical = 2.dp)
      .clickable(enabled = pc != null) {
        if (!DeviceAuth.available(context)) {
          noLock = true
        } else {
          activity?.promptAuth("Unlock PC settings", "Verify with your phone's lock") { r ->
            if (r == DeviceAuth.Result.OK) showPinDialog = true
          }
        }
      },
  )

  if (showPinDialog && pc != null) {
    SetPcPinDialog(
      pcName = pc!!.name,
      hasExisting = hasSecret,
      onDismiss = { showPinDialog = false },
    )
  }
  if (noLock) {
    AlertDialog(
      onDismissRequest = { noLock = false },
      title = { Text("Set a screen lock first") },
      text = { Text("Add a PIN, pattern, or fingerprint lock in your phone's Settings so Pair Up can protect your Windows PIN.") },
      confirmButton = { TextButton(onClick = { noLock = false }) { Text("OK") } },
    )
  }
}

@Composable
internal fun SetPcPinDialog(
  pcName: String,
  hasExisting: Boolean,
  onDismiss: () -> Unit,
  onSaved: (() -> Unit)? = null,
) {
  var pin by remember { mutableStateOf("") }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Windows PIN / Password") },
    text = {
      Column {
        Text("Saved encrypted on this phone for $pcName. Always requires your fingerprint before unlocking.")
        OutlinedTextField(
          value = pin,
          onValueChange = { if (it.toByteArray(Charsets.UTF_8).size <= 128) pin = it },
          label = { Text("PIN or password") },
          singleLine = true,
          visualTransformation = PasswordVisualTransformation(),
          modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
        )
      }
    },
    confirmButton = {
      TextButton(
        enabled = pin.isNotEmpty(),
        onClick = {
          app.prefs.saveUnlockSecret(pin)
          pin = ""
          onDismiss()
          onSaved?.invoke()
        },
      ) { Text("Save") }
    },
    dismissButton = {
      if (hasExisting) {
        TextButton(
          onClick = {
            app.prefs.clearUnlockSecret()
            pin = ""
            onDismiss()
          },
        ) { Text("Clear") }
      } else {
        TextButton(onClick = { pin = ""; onDismiss() }) { Text("Cancel") }
      }
    },
  )
}
