package com.pairup.app.ui

import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.TvOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pairup.app.MainActivity
import com.pairup.app.actions.DeviceAuth
import com.pairup.app.net.LinkState
import com.pairup.app.net.Proto
import com.pairup.app.net.SystemAction
import com.pairup.app.ui.screens.SetPcPinDialog
import kotlinx.coroutines.delay

private data class PowerAction(
  /** Settings key (Prefs.POWER_ITEMS_DEFAULT) for order and hiding. */
  val key: String,
  val label: String,
  val name: String,
  val icon: ImageVector,
  val action: Int,
  /** Needs "Allow power controls" on the PC. */
  val gated: Boolean,
  /** Non-null = ask first. */
  val confirm: String?,
)

private val actions = listOf(
  PowerAction("lock", "Lock", "Lock", Icons.Filled.Lock, SystemAction.LOCK, false, null),
  PowerAction("screen_off", "Screen", "Screen off", Icons.Filled.TvOff, SystemAction.DISPLAY_OFF, false, null),
  PowerAction("sleep", "Sleep", "Sleep", Icons.Filled.Bedtime, SystemAction.SLEEP, true, "Put the PC to sleep?"),
  PowerAction("sign_out", "Sign out", "Sign out", Icons.AutoMirrored.Filled.Logout, SystemAction.SIGN_OUT, true, "Sign out of Windows? Unsaved work may be lost."),
  PowerAction("restart", "Restart", "Restart", Icons.Filled.RestartAlt, SystemAction.RESTART, true, "Restart the PC in 20 seconds?"),
  PowerAction("shutdown", "Off", "Shut down", Icons.Filled.PowerSettingsNew, SystemAction.SHUTDOWN, true, "Shut down the PC in 20 seconds?"),
)

/** Icon for a power bar key, for the Settings arrange list. */
fun powerItemIcon(key: String): ImageVector? = actions.firstOrNull { it.key == key }?.icon

/** Horizontal power bar with proper labels, in the sheet of the PC button. */
@Composable
fun PowerBar(
  expanded: Boolean,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
  sidePadding: androidx.compose.ui.unit.Dp = Ui.ScreenPadding,
) {
  val conn = app.conn
  val context = LocalContext.current
  val activity = LocalActivity.current as? MainActivity
  val caps by conn.caps.collectAsState()
  val pcLocked by conn.pcLocked.collectAsState()
  val state by conn.state.collectAsState()
  val pc by app.prefs.pc.collectAsState()
  val hasUnlockSecret by app.prefs.unlockSecretSet.collectAsState()
  val online = state is LinkState.Online
  val allowed = caps and Proto.CAP_POWER != 0
  val unlockReady = caps and Proto.CAP_UNLOCK != 0
  val order by app.prefs.powerOrder.collectAsState()
  val hidden by app.prefs.powerHidden.collectAsState()
  val shown = order.mapNotNull { k -> actions.firstOrNull { it.key == k } }.filter { it.key !in hidden }
  var confirm by remember { mutableStateOf<PowerAction?>(null) }
  var notAllowed by remember { mutableStateOf(false) }
  var unlockServiceMissing by remember { mutableStateOf(false) }
  var unlockNoPhoneLock by remember { mutableStateOf(false) }
  var showSetPin by remember { mutableStateOf(false) }
  var awaitingUnlockReply by remember { mutableStateOf(false) }
  var secondsLeft by remember { mutableIntStateOf(0) }

  LaunchedEffect(awaitingUnlockReply) {
    if (!awaitingUnlockReply) return@LaunchedEffect
    delay(6000)
    if (awaitingUnlockReply) {
      awaitingUnlockReply = false
      Toast.makeText(context, "No unlock response from PC — make sure PairUp Desktop is updated", Toast.LENGTH_LONG).show()
    }
  }

  LaunchedEffect(Unit) {
    conn.unlockReply.collect { st ->
      awaitingUnlockReply = false
      when (st) {
        Proto.UNLOCK_TYPED -> app.prefs.recordUnlockSuccess()
        Proto.UNLOCK_FAILED -> app.prefs.recordUnlockFailure()
      }
      val msg = when (st) {
        Proto.UNLOCK_TYPED -> "Unlock sent to ${pc?.name ?: "PC"}"
        Proto.UNLOCK_NOT_LOCKED -> "PC is already unlocked"
        Proto.UNLOCK_NOT_SET_UP -> "Lock screen service is not set up on PC"
        Proto.UNLOCK_RATE_LIMITED -> "Too many failed attempts — try again in 15 min"
        Proto.UNLOCK_NOT_LOCAL -> "Unlock works only on local Wi-Fi or USB"
        Proto.UNLOCK_PASSWORD_FIRST -> "Unlock PC once after boot before using phone unlock"
        else -> "Could not type on PC lock screen"
      }
      Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
      if (st == Proto.UNLOCK_TYPED || st == Proto.UNLOCK_NOT_LOCKED) onDismiss()
    }
  }

  LaunchedEffect(secondsLeft > 0) {
    while (secondsLeft > 0) {
      delay(1000)
      secondsLeft--
    }
  }

  Column(modifier.fillMaxWidth()) {
    if (secondsLeft > 0) {
      OutlinedButton(
        onClick = { conn.system(SystemAction.CANCEL_SHUTDOWN); secondsLeft = 0 },
        modifier = Modifier.fillMaxWidth().padding(horizontal = sidePadding, vertical = 4.dp),
      ) { Text("Cancel ($secondsLeft s)") }
    }
    AnimatedVisibility(
      visible = expanded,
      enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
      exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
    ) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState())
          .padding(horizontal = sidePadding, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        if (shown.isEmpty()) {
          Text(
            "All power buttons are hidden. Show them in Settings > Power bar.",
            fontSize = 12.sp, color = Jn.Muted, modifier = Modifier.padding(vertical = 10.dp),
          )
        }
        shown.forEach { a ->
          val isUnlockAction = a.key == "lock" && pcLocked
          val icon = if (isUnlockAction) Icons.Filled.LockOpen else a.icon
          val label = if (isUnlockAction) "Unlock" else a.name
          val dim = a.gated && !allowed
          val enabled = online
          val tint = if (!enabled || dim) Jn.Muted.copy(alpha = 0.45f) else Jn.White
          val shape = RoundedCornerShape(12.dp)
          Row(
            modifier = Modifier
              .height(38.dp)
              .neuRaised(12.dp, elevation = 3.dp)
              .clip(shape)
              .clickable(enabled = enabled) {
                ClickSound.play(ClickTone.ACTION)
                when {
                  isUnlockAction -> {
                    when {
                      !unlockReady -> unlockServiceMissing = true
                      app.prefs.unlockLockoutRemainingMs() > 0L -> {
                        val mins = ((app.prefs.unlockLockoutRemainingMs() + 59_999L) / 60_000L).coerceAtLeast(1L)
                        Toast.makeText(context, "Too many failed attempts — try again in ${mins}m", Toast.LENGTH_SHORT).show()
                      }
                      !DeviceAuth.available(context) -> unlockNoPhoneLock = true
                      !hasUnlockSecret -> {
                        activity?.promptAuth("Save Windows PIN / password", "Verify with your phone's lock") { r ->
                          if (r == DeviceAuth.Result.OK) showSetPin = true
                        }
                      }
                      else -> {
                        activity?.promptAuth("Unlock ${pc?.name ?: "PC"}", "Use fingerprint to unlock your PC") { r ->
                          if (r == DeviceAuth.Result.OK) {
                            val secret = app.prefs.loadUnlockSecret()
                            if (secret != null) {
                              awaitingUnlockReply = true
                              conn.unlock(secret)
                              secret.fill(0)
                            } else {
                              showSetPin = true
                            }
                          }
                        }
                      }
                    }
                  }
                  dim -> notAllowed = true
                  a.confirm == null -> {
                    conn.system(a.action)
                    onDismiss()
                  }
                  else -> confirm = a
                }
              }
              .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(
              label,
              fontSize = 12.sp,
              fontWeight = FontWeight.Medium,
              color = tint,
              maxLines = 1,
            )
          }
        }
      }
    }
  }

  confirm?.let { a ->
    AlertDialog(
      onDismissRequest = { confirm = null },
      icon = { Icon(a.icon, null) },
      title = { Text(a.name) },
      text = { Text(a.confirm ?: "") },
      confirmButton = {
        Button(
          onClick = {
            conn.system(a.action)
            // Stays open for the countdown and its Cancel button.
            val counts = a.action == SystemAction.RESTART || a.action == SystemAction.SHUTDOWN
            if (counts) secondsLeft = 20
            confirm = null
            if (!counts) onDismiss()
          },
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
        ) { Text(a.name) }
      },
      dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
    )
  }
  if (notAllowed) {
    AlertDialog(
      onDismissRequest = { notAllowed = false },
      title = { Text("Turned off on the PC") },
      text = { Text("Right-click the Pair Up tray icon and tick \"Allow power controls\".") },
      confirmButton = { TextButton(onClick = { notAllowed = false }) { Text("OK") } },
    )
  }
  if (unlockServiceMissing) {
    AlertDialog(
      onDismissRequest = { unlockServiceMissing = false },
      title = { Text("Lock screen service not installed") },
      text = { Text("Open PairUp on your PC -> Settings -> Lock screen control service -> Install / Update.") },
      confirmButton = { TextButton(onClick = { unlockServiceMissing = false }) { Text("OK") } },
    )
  }
  if (unlockNoPhoneLock) {
    AlertDialog(
      onDismissRequest = { unlockNoPhoneLock = false },
      title = { Text("Set a screen lock first") },
      text = { Text("Add a PIN, pattern, or fingerprint lock in your phone's Settings to use fingerprint PC unlock.") },
      confirmButton = { TextButton(onClick = { unlockNoPhoneLock = false }) { Text("OK") } },
    )
  }
  if (showSetPin && pc != null) {
    SetPcPinDialog(
      pcName = pc!!.name,
      hasExisting = hasUnlockSecret,
      onDismiss = { showSetPin = false },
      onSaved = {
        val secret = app.prefs.loadUnlockSecret()
        if (secret != null) {
          awaitingUnlockReply = true
          conn.unlock(secret)
          secret.fill(0)
        }
      },
    )
  }
}

/** Compact power controls: one row of small icon buttons. */
@Composable
fun PowerRow(modifier: Modifier = Modifier) {
  val conn = app.conn
  val caps by conn.caps.collectAsState()
  val pcLocked by conn.pcLocked.collectAsState()
  val state by conn.state.collectAsState()
  val online = state is LinkState.Online
  val allowed = caps and Proto.CAP_POWER != 0
  var confirm by remember { mutableStateOf<PowerAction?>(null) }
  var notAllowed by remember { mutableStateOf(false) }
  var secondsLeft by remember { mutableIntStateOf(0) }

  LaunchedEffect(secondsLeft > 0) {
    while (secondsLeft > 0) {
      delay(1000)
      secondsLeft--
    }
  }

  Column(modifier) {
    if (secondsLeft > 0) {
      OutlinedButton(
        onClick = { conn.system(SystemAction.CANCEL_SHUTDOWN); secondsLeft = 0 },
        modifier = Modifier.fillMaxWidth(),
      ) { Text("Cancel ($secondsLeft s)") }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      actions.forEach { a ->
        val dim = a.gated && !allowed
        HoldButton(
          onDown = {},
          onUp = { done ->
            if (!done) return@HoldButton
            when {
              dim -> notAllowed = true
              a.confirm == null -> conn.system(a.action)
              else -> confirm = a
            }
          },
          modifier = Modifier.weight(1f).height(48.dp),
          description = a.name,
          enabled = online,
          color = MaterialTheme.colorScheme.surfaceContainer,
        ) { pressed ->
          val tint = when {
            !online || dim -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
            pressed -> MaterialTheme.colorScheme.onPrimary
            else -> MaterialTheme.colorScheme.onSurface
          }
          Icon(a.icon, null, tint = tint, modifier = Modifier.size(22.dp))
        }
      }
    }
  }

  confirm?.let { a ->
    AlertDialog(
      onDismissRequest = { confirm = null },
      icon = { Icon(a.icon, null) },
      title = { Text(a.name) },
      text = { Text(a.confirm ?: "") },
      confirmButton = {
        Button(
          onClick = {
            conn.system(a.action)
            if (a.action == SystemAction.RESTART || a.action == SystemAction.SHUTDOWN) secondsLeft = 20
            confirm = null
          },
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
        ) { Text(a.name) }
      },
      dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
    )
  }
  if (notAllowed) {
    AlertDialog(
      onDismissRequest = { notAllowed = false },
      title = { Text("Turned off on the PC") },
      text = { Text("Right-click the Pair Up tray icon and tick \"Allow power controls\".") },
      confirmButton = { TextButton(onClick = { notAllowed = false }) { Text("OK") } },
    )
  }
}
