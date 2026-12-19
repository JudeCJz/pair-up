@file:OptIn(ExperimentalMaterial3Api::class)

package com.pcremote.app.ui.screens

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.pcremote.app.data.SavedPc
import com.pcremote.app.net.Discovery
import com.pcremote.app.net.FoundPc
import com.pcremote.app.net.PairResult
import com.pcremote.app.ui.BackTo
import com.pcremote.app.ui.Gap
import com.pcremote.app.ui.Note
import com.pcremote.app.ui.SectionTitle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val TRAY_HINT = "in the tray next to the clock (it may be under the ^ arrow)"

@Composable
fun ConnectScreen(saved: SavedPc?, onPaired: (SavedPc) -> Unit, onBack: (() -> Unit)?) {
  val context = LocalContext.current
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val scope = rememberCoroutineScope()
  val found = remember { mutableStateListOf<FoundPc>() }
  var onWifi by remember { mutableStateOf(true) }
  var searchedLong by remember { mutableStateOf(false) }
  var pairTarget by remember { mutableStateOf<FoundPc?>(null) }
  var manual by remember { mutableStateOf(false) }

  if (onBack != null) BackTo(onBack)

  // Searching only runs while the screen is visible, so it never drains the battery.
  LaunchedEffect(Unit) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      launch {
        while (true) {
          onWifi = Discovery.onLocalNetwork(context)
          delay(2000)
        }
      }
      launch {
        delay(6000)
        searchedLong = true
      }
      Discovery.scan(context) { pc ->
        scope.launch {
          val i = found.indexOfFirst { it.host == pc.host }
          if (i < 0) found += pc else if (found[i] != pc) found[i] = pc
        }
      }
    }
  }

  /** The PC this phone is already paired with: reconnect with its token, no PIN. */
  fun isSaved(pc: FoundPc) = saved != null && saved.token != 0L && pc.name.equals(saved.name, ignoreCase = true)

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text(if (onBack == null) "Welcome" else "Connect to a PC", fontWeight = FontWeight.SemiBold) },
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
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item {
        Text("Control your PC from this phone", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Gap(12)
        Steps()
      }

      if (!onWifi) {
        item {
          val ink = MaterialTheme.colorScheme.onErrorContainer
          Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
            Column(Modifier.padding(16.dp)) {
              Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.WifiOff, null, tint = ink)
                Spacer(Modifier.size(12.dp))
                Text("This phone isn't on Wi-Fi", fontWeight = FontWeight.SemiBold, color = ink)
              }
              Gap(4)
              Text("Connect to the same Wi-Fi network as your PC.", style = MaterialTheme.typography.bodySmall, color = ink)
              TextButton(
                onClick = { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) },
                colors = ButtonDefaults.textButtonColors(contentColor = ink),
                modifier = Modifier.align(Alignment.End),
              ) { Text("Wi-Fi settings") }
            }
          }
        }
      }

      item {
        Row(verticalAlignment = Alignment.CenterVertically) {
          SectionTitle("PCs on this network", Modifier.weight(1f))
          CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
          Spacer(Modifier.size(8.dp))
          Note("Searching")
        }
      }

      items(found, key = { it.host }) { pc ->
        val paired = isSaved(pc)
        Card(
          onClick = {
            if (paired) onPaired(SavedPc(pc.host, saved!!.name, saved.token)) else pairTarget = pc
          },
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
          ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = { Icon(Icons.Filled.Computer, null, tint = MaterialTheme.colorScheme.primary) },
            headlineContent = { Text(pc.name, fontWeight = FontWeight.SemiBold) },
            supportingContent = { Text(if (paired) "Paired · tap to connect" else "${pc.host} · tap to pair") },
            trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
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
                  "• Is PC Remote running? Its blue icon is $TRAY_HINT.\n" +
                    "• Are both devices on the same Wi-Fi? Guest networks often block this.\n" +
                    "• Windows Firewall must allow PC Remote. On the PC, right-click the tray icon and " +
                    "choose \"Fix firewall…\".\n" +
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
    val oldToken = if (saved != null && pc.name.equals(saved.name, ignoreCase = true)) saved.token else 0L
    PinDialog(pc = pc, oldToken = oldToken, onDismiss = { pairTarget = null }, onPaired = { pairTarget = null; onPaired(it) })
  }
  if (manual) {
    ManualAddressDialog(onDismiss = { manual = false }, onNext = { host -> manual = false; pairTarget = FoundPc(host, host) })
  }
}

@Composable
private fun Steps() {
  val steps = listOf(
    "Install and run PC Remote on your Windows PC (PCRemote.exe). A blue phone icon appears $TRAY_HINT.",
    "Connect this phone to the same Wi-Fi as the PC.",
    "Tap your PC below and enter the 4-digit PIN shown when you click that icon.",
  )
  Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    steps.forEachIndexed { i, s ->
      Row(verticalAlignment = Alignment.Top) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp)) {
          Box(contentAlignment = Alignment.Center) {
            Text("${i + 1}", color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelLarge)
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
private fun PinDialog(pc: FoundPc, oldToken: Long, onDismiss: () -> Unit, onPaired: (SavedPc) -> Unit) {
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
      when (val r = Discovery.pair(context, pc.host, pin, phoneName(context), oldToken)) {
        is PairResult.Ok -> onPaired(SavedPc(pc.host, r.pcName, r.token))
        PairResult.WrongPin -> error = "That PIN doesn't match. Click the PC Remote tray icon on the PC to see the right one."
        PairResult.Locked -> error = "Too many wrong tries. Wait one minute, then try again."
        PairResult.NoReply -> error = "The PC didn't answer. Make sure PC Remote is running. If it is, right-click its tray " +
          "icon and choose \"Fix firewall…\"."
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
        Text("Enter the 4-digit PIN. To see it, click the PC Remote icon $TRAY_HINT.")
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
            Note("Connecting…")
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
        Text("Click the PC Remote tray icon on the PC. Its window shows the address, for example 192.168.1.20.")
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
