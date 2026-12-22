package com.pcremote.app.notify

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.Note
import com.pcremote.app.ui.SectionTitle
import com.pcremote.app.ui.Ui
import com.pcremote.app.ui.app
import com.pcremote.app.ui.neuRaised
import kotlinx.coroutines.launch

/** "Notifications to PC": the switch, Android's permission, a test, and which apps to leave out. */
@Composable
fun NotificationsScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val on by app.prefs.notifyPc.collectAsState()
  val muted by app.prefs.notifyMuted.collectAsState()
  val apps by app.prefs.notifyApps.collectAsState()
  var allowed by remember { mutableStateOf(NotificationRelay.allowed(context)) }
  LifecycleResumeEffect(Unit) {
    allowed = NotificationRelay.allowed(context) // back from Android's settings
    onPauseOrDispose {}
  }
  BackHandler(onBack = onBack)

  fun open(intent: Intent) = runCatching { context.startActivity(intent) }
    .onFailure { Toast.makeText(context, "Couldn't open Android's settings", Toast.LENGTH_SHORT).show() }

  Box(Modifier.fillMaxSize().background(Jn.Black).safeDrawingPadding()) {
    Column(Modifier.fillMaxSize()) {
      Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Jn.White) }
        Text("Notifications to PC", style = MaterialTheme.typography.titleMedium, color = Jn.White)
      }
      Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Ui.ScreenPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Panel {
          Line("Show this phone's notifications on the PC", on) {
            app.prefs.setNotifyPc(it)
            NotificationRelay.ensureBound(context)
          }
          Note("At home and over the internet, also while this app is closed. Encrypted, sent only to your PC.")
        }
        if (on && !allowed) Panel {
          Text("Android has to allow it", style = MaterialTheme.typography.titleSmall, color = Jn.White)
          Note("Turn on \"Notifications to PC\" in the list that opens. If the switch is grey: open App info, tap the three dots at the top, \"Allow restricted settings\", and try again.")
          Button(onClick = { open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }, Modifier.fillMaxWidth()) { Text("Open notification access") }
          OutlinedButton(onClick = { open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }, Modifier.fillMaxWidth()) {
            Text("App info")
          }
        }
        OutlinedButton(
          onClick = {
            PcNotifier.send(context, "PC Remote", "Test", "Phone notifications will look like this") { ok ->
              scope.launch {
                Toast.makeText(context, if (ok) "Sent. Look at the PC." else "The PC didn't answer. It needs the newest PC Remote.", Toast.LENGTH_LONG).show()
              }
            }
          },
          modifier = Modifier.fillMaxWidth(),
        ) { Text("Send a test") }
        SectionTitle("Apps")
        if (apps.isEmpty()) Note("Apps appear here after their first notification, so you can leave some out.")
        else Panel {
          apps.entries.sortedBy { it.value.lowercase() }.forEach { (pkg, label) ->
            Line(label, pkg !in muted) { app.prefs.setNotifyMuted(pkg, !it) }
          }
        }
      }
    }
  }
}

@Composable
private fun Panel(content: @Composable () -> Unit) = Column(
  Modifier.fillMaxWidth().neuRaised(Ui.KeyRadius, elevation = 4.dp).clip(RoundedCornerShape(Ui.KeyRadius)).padding(horizontal = 14.dp, vertical = 10.dp),
  verticalArrangement = Arrangement.spacedBy(8.dp),
) { content() }

@Composable
private fun Line(title: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(
  Modifier.fillMaxWidth().toggleable(value = on, role = Role.Switch, onValueChange = onChange),
  verticalAlignment = Alignment.CenterVertically,
) {
  Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Jn.White)
  Switch(checked = on, onCheckedChange = null)
}
