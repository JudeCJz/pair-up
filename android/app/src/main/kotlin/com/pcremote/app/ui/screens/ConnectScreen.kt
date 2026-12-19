@file:OptIn(ExperimentalMaterial3Api::class)

package com.pcremote.app.ui.screens

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcremote.app.data.SavedPc
import com.pcremote.app.net.Discovery
import com.pcremote.app.net.FoundPc
import com.pcremote.app.net.PairResult
import com.pcremote.app.ui.BackTo
import com.pcremote.app.ui.Gap
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun ConnectScreen(onPaired: (SavedPc) -> Unit, onBack: (() -> Unit)?) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val found = remember { mutableStateListOf<FoundPc>() }
  var onWifi by remember { mutableStateOf(true) }
  var searchedLong by remember { mutableStateOf(false) }
  var pairTarget by remember { mutableStateOf<FoundPc?>(null) }
  var manual by remember { mutableStateOf(false) }

  if (onBack != null) BackTo(onBack)

  LaunchedEffect(Unit) {
    while (true) {
      onWifi = Discovery.onLocalNetwork(context)
      delay(2000)
    }
  }
  LaunchedEffect(Unit) {
    delay(6000)
    searchedLong = true
  }
  LaunchedEffect(Unit) {
    Discovery.scan(context) { pc ->
      scope.launch {
        val i = found.indexOfFirst { it.host == pc.host }
        if (i < 0) found += pc else if (found[i] != pc) found[i] = pc
      }
    }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text(if (onBack == null) "Welcome" else "Connect to a PC") },
        navigationIcon = {
          if (onBack != null) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
          }
        },
      )
    },
  ) { padding ->
    LazyColumn(
      Modifier.padding(padding).fillMaxSize(),
      contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item {
        Text("Control your PC from this phone", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Gap(12)
        Steps()
      }

      if (!onWifi) {
        item {
          Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
              Icon(Icons.Filled.WifiOff, null, tint = MaterialTheme.colorScheme.onErrorContainer)
              Spacer(Modifier.size(12.dp))
              Column(Modifier.weight(1f)) {
                Text("This phone isn't on Wi-Fi", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onErrorContainer)
                Text(
                  "Connect to the same Wi-Fi network as your PC.",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onErrorContainer,
                )
              }
              TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }) { Text("Wi-Fi settings") }
            }
          }
        }
      }

      item {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
          Text("PCs on this network", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
          CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
          Spacer(Modifier.size(8.dp))
          Text("Searching", style = MaterialTheme.typography.bodySmall)
        }
      }

      items(found, key = { it.host }) { pc ->
        Card(onClick = { pairTarget = pc }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
          ListItem(
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            leadingContent = { Icon(Icons.Filled.Computer, null, tint = MaterialTheme.colorScheme.primary) },
            headlineContent = { Text(pc.name, fontWeight = FontWeight.SemiBold) },
            supportingContent = { Text(pc.host) },
            trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Connect") },
          )
        }
      }

      if (found.isEmpty()) {
        item {
          Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.medium) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
              if (!searchedLong) {
                Text("Looking for PCs running PC Remote…", style = MaterialTheme.typography.bodyMedium)
              } else {
                Text("No PC found yet", style = MaterialTheme.typography.titleSmall)
                Gap(4)
                Text(
                  "• Is PC Remote running? Its icon sits in the tray next to the clock.\n" +
                    "• Are both devices on the same Wi-Fi? Guest networks often block this.\n" +
                    "• Did Windows ask about the firewall? It must be allowed on Private networks.\n" +
                    "• Still nothing? Enter the PC's address by hand. Click the tray icon to see it.",
                  style = MaterialTheme.typography.bodySmall,
                )
              }
            }
          }
        }
      }

      item {
        OutlinedButton(onClick = { manual = true }, modifier = Modifier.fillMaxWidth()) { Text("Enter PC address manually") }
      }
    }
  }

  pairTarget?.let { pc ->
    PinDialog(pc = pc, onDismiss = { pairTarget = null }, onPaired = { pairTarget = null; onPaired(it) })
  }
  if (manual) {
    ManualAddressDialog(onDismiss = { manual = false }, onNext = { host -> manual = false; pairTarget = FoundPc(host, host) })
  }
}

@Composable
private fun Steps() {
  val steps = listOf(
    "Run PC Remote on your Windows PC. A blue phone icon appears in the tray.",
    "Connect this phone to the same Wi-Fi as the PC.",
    "Tap your PC below and enter the 4-digit PIN shown on the PC.",
  )
  Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    steps.forEachIndexed { i, s ->
      Row(verticalAlignment = Alignment.Top) {
        Box(
          Modifier.size(26.dp).padding(0.dp),
          contentAlignment = Alignment.Center,
        ) {
          Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp)) {
            Box(contentAlignment = Alignment.Center) {
              Text("${i + 1}", color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
          }
        }
        Spacer(Modifier.size(12.dp))
        Text(s, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 3.dp))
      }
    }
  }
}

private fun phoneName(context: android.content.Context): String =
  Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() }
    ?: "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"

@Composable
private fun PinDialog(pc: FoundPc, onDismiss: () -> Unit, onPaired: (SavedPc) -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var pin by remember { mutableStateOf("") }
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }
  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { focus.requestFocus() }

  fun submit() {
    if (pin.length != 4 || busy) return
    busy = true
    error = null
    scope.launch {
      when (val r = Discovery.pair(pc.host, pin, phoneName(context))) {
        is PairResult.Ok -> onPaired(SavedPc(pc.host, r.pcName, r.token))
        PairResult.WrongPin -> error = "That PIN doesn't match. Click the PC Remote tray icon on the PC to see the right one."
        PairResult.Locked -> error = "Too many wrong tries. Wait one minute, then try again."
        PairResult.NoReply -> error = "The PC didn't answer. Make sure PC Remote is running and Windows Firewall allows it on Private networks."
      }
      if (error != null) pin = ""
      busy = false
    }
  }

  AlertDialog(
    onDismissRequest = { if (!busy) onDismiss() },
    title = { Text("Connect to ${pc.name}") },
    text = {
      Column {
        Text("Enter the 4-digit PIN. To see it, click the PC Remote icon in the PC's system tray.")
        Gap(16)
        OutlinedTextField(
          value = pin,
          onValueChange = { v ->
            pin = v.filter { it.isDigit() }.take(4)
            if (pin.length == 4) submit()
          },
          label = { Text("PIN") },
          singleLine = true,
          enabled = !busy,
          isError = error != null,
          textStyle = MaterialTheme.typography.headlineMedium.copy(textAlign = TextAlign.Center, letterSpacing = 12.sp),
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
          keyboardActions = KeyboardActions(onDone = { submit() }),
          modifier = Modifier.fillMaxWidth().focusRequester(focus),
        )
        if (busy) {
          Gap(8)
          Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.size(8.dp))
            Text("Connecting…", style = MaterialTheme.typography.bodySmall)
          }
        }
        error?.let {
          Gap(8)
          Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
      }
    },
    confirmButton = { Button(onClick = ::submit, enabled = pin.length == 4 && !busy) { Text("Connect") } },
    dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") } },
  )
}

@Composable
private fun ManualAddressDialog(onDismiss: () -> Unit, onNext: (String) -> Unit) {
  var host by remember { mutableStateOf("") }
  val valid = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""").matchEntire(host.trim())
    ?.groupValues?.drop(1)?.all { it.toInt() in 0..255 } == true
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Enter PC address") },
    text = {
      Column {
        Text("Click the PC Remote tray icon on the PC. The pairing window shows its address, for example 192.168.1.20.")
        Gap(12)
        OutlinedTextField(
          value = host,
          onValueChange = { host = it.filter { c -> c.isDigit() || c == '.' }.take(15) },
          label = { Text("IP address") },
          singleLine = true,
          isError = host.isNotEmpty() && !valid,
          supportingText = { if (host.isNotEmpty() && !valid) Text("Use four numbers separated by dots") },
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
          keyboardActions = KeyboardActions(onNext = { if (valid) onNext(host.trim()) }),
          modifier = Modifier.fillMaxWidth(),
        )
      }
    },
    confirmButton = { Button(onClick = { onNext(host.trim()) }, enabled = valid) { Text("Next") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}
