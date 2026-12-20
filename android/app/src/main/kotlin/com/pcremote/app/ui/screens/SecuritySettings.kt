package com.pcremote.app.ui.screens

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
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
import androidx.compose.ui.unit.dp
import com.pcremote.app.actions.DeviceAuth
import com.pcremote.app.ui.app

/** Security settings (App lock). */
@Composable
fun V14aSettings() {
  AppLockSection()
}

@Composable
private fun AppLockSection() {
  val context = LocalContext.current
  val on by app.prefs.appLock.collectAsState()
  var noLock by remember { mutableStateOf(false) }

  ListItem(
    headlineContent = { Text("App lock") },
    supportingContent = { Text("Fingerprint or screen lock when opening PC Remote, and after 30 s away") },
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
      text = { Text("This phone has no PIN, pattern or password, so PC Remote can't check it's you. Add a screen lock in the phone's Settings, Security, then turn this on.") },
      confirmButton = { TextButton(onClick = { noLock = false }) { Text("OK") } },
    )
  }
}
