package com.pairup.app.ui.screens

import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.pairup.app.actions.DeviceAuth
import com.pairup.app.data.UnlockKeyStore
import com.pairup.app.net.Connection
import com.pairup.app.net.LinkState
import com.pairup.app.net.Proto
import com.pairup.app.ui.Jn
import com.pairup.app.ui.app

/** Security settings (App lock & NectarLink-style fingerprint PC unlock). */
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
  val pc by app.prefs.pc.collectAsState()
  val enrolled by app.prefs.unlockEnrolled.collectAsState()
  val connState by app.conn.state.collectAsState()
  val route by app.conn.route.collectAsState()
  val onlineLocal = connState is LinkState.Online && route != Connection.Route.RELAY
  var enrolling by remember { mutableStateOf(false) }
  var showRemoveDialog by remember { mutableStateOf(false) }
  var noLock by remember { mutableStateOf(false) }

  LaunchedEffect(Unit) {
    app.conn.unlockEnrollReply.collect { st ->
      enrolling = false
      val msg = when (st) {
        Proto.UNLOCK_ENROLL_OK -> "Fingerprint unlock enrolled for ${pc?.name ?: "PC"}"
        Proto.UNLOCK_ENROLL_NOT_LOCAL -> "Connect on local Wi-Fi or USB to enroll"
        else -> "Failed to enroll fingerprint unlock key"
      }
      app.prefs.refreshUnlockEnrolled()
      Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }
  }

  val statusText = when {
    pc == null -> "Pair a PC first"
    !DeviceAuth.available(context) -> "Requires a fingerprint / screen lock"
    enrolling -> "Enrolling hardware-backed key on ${pc!!.name}…"
    enrolled -> "Enrolled for ${pc!!.name}. Select the Pair Up tile on the Windows lock screen to unlock (no password stored on phone)."
    !onlineLocal -> "Connect to ${pc!!.name} on local Wi-Fi or USB to enroll"
    else -> "Not enrolled. Creates a hardware-backed fingerprint key bound to ${pc!!.name}."
  }

  Column(
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Text("Unlock PC with fingerprint", style = MaterialTheme.typography.titleMedium, color = Jn.White)
    Text(statusText, style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Button(
        enabled = pc != null && !enrolling && (onlineLocal || !DeviceAuth.available(context)),
        onClick = {
          val currentPc = pc ?: return@Button
          if (!DeviceAuth.available(context)) {
            noLock = true
          } else {
            val pub = UnlockKeyStore.generateKeyPair(currentPc.token)
            if (pub != null) {
              enrolling = true
              app.conn.enrollUnlockKey(pub, Build.MODEL.orEmpty())
            } else {
              Toast.makeText(context, "Couldn't create hardware fingerprint key", Toast.LENGTH_SHORT).show()
            }
          }
        },
        colors = ButtonDefaults.buttonColors(containerColor = Jn.Red),
      ) {
        Text(
          when {
            enrolling -> "Enrolling…"
            enrolled -> "Re-enroll"
            else -> "Enroll"
          },
        )
      }
      if (enrolled && pc != null) {
        OutlinedButton(
          onClick = {
            val ok = UnlockKeyStore.prepareSignature(pc!!.token) != null
            Toast.makeText(
              context,
              if (ok) "Hardware fingerprint key is ready" else "Key invalidated — tap Re-enroll",
              Toast.LENGTH_SHORT,
            ).show()
          },
        ) {
          Text("Check key")
        }
        TextButton(onClick = { showRemoveDialog = true }) {
          Text("Remove", color = Jn.Red)
        }
      }
    }
    Text(
      "On PC: Settings → Lock, unlock and wake → Install/Update (requires PairUpCredProv.dll on the lock screen).",
      style = MaterialTheme.typography.bodySmall,
      color = Jn.Muted,
    )
  }

  if (showRemoveDialog && pc != null) {
    AlertDialog(
      onDismissRequest = { showRemoveDialog = false },
      title = { Text("Remove fingerprint unlock?") },
      text = { Text("Removes this phone's enrolled fingerprint key for ${pc!!.name}. You can enroll again anytime on local Wi-Fi.") },
      confirmButton = {
        TextButton(onClick = {
          app.conn.removeUnlockKey()
          app.prefs.clearUnlockKey()
          showRemoveDialog = false
        }) { Text("Remove") }
      },
      dismissButton = {
        TextButton(onClick = { showRemoveDialog = false }) { Text("Cancel") }
      },
    )
  }

  if (noLock) {
    AlertDialog(
      onDismissRequest = { noLock = false },
      title = { Text("Set a screen lock first") },
      text = { Text("Add a fingerprint lock in your phone's Settings so Pair Up can create a hardware-backed unlock key.") },
      confirmButton = { TextButton(onClick = { noLock = false }) { Text("OK") } },
    )
  }
}
