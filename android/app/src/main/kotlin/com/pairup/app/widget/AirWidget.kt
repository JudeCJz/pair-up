package com.pairup.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.RemoteViews
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pairup.app.App
import com.pairup.app.R
import com.pairup.app.actions.DeviceAuth
import com.pairup.app.net.LinkState
import com.pairup.app.ui.Jn
import com.pairup.app.ui.PairUpTheme
import com.pairup.app.ui.screens.AirMouseSensor
import com.pairup.app.ui.screens.AirMouseState
import com.pairup.app.ui.screens.MouseButtons
import com.pairup.app.ui.screens.Pad
import com.pairup.app.ui.statusText

/** Air pointer: opens [AirPadActivity]. A widget only gets taps, never a held finger or the sensors. */
class AirWidget : AppWidgetProvider() {
  override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) {
    update(context)
    Widgets.probe(context)
  }

  companion object {
    fun update(context: Context) {
      val ids = Widgets.ids(context, AirWidget::class.java)
      if (ids.isEmpty()) return
      val online = Widgets.isConnected(context)
      val v = RemoteViews(context.packageName, R.layout.widget_air)
      v.setInt(R.id.w_root, "setBackgroundResource", if (online) R.drawable.widget_card else R.drawable.widget_card_none)
      v.setViewVisibility(R.id.w_icon, if (online) View.VISIBLE else View.INVISIBLE)
      val open = Intent(context, AirPadActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      v.setOnClickPendingIntent(R.id.w_root, PendingIntent.getActivity(context, 71, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
      AppWidgetManager.getInstance(context).updateAppWidget(ids, v)
    }
  }
}

/**
 * A pad over the home screen: hold it and move the phone to steer the PC's pointer, tap to click,
 * two fingers to scroll. A tap above it closes it. Connected only while it is open.
 */
class AirPadActivity : ComponentActivity() {
  private var allowed by mutableStateOf(false)
  private var asking = false
  private var started = false

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val app = App.instance
    if (app.prefs.pc.value == null) {
      Widgets.toast(this, "Pair with a PC first")
      return finish()
    }
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    val auth = DeviceAuth(this)
    // "Lock the app" is for this way in as well.
    if (app.prefs.appLock.value && DeviceAuth.available(this)) {
      asking = true
      window.decorView.post {
        auth.prompt("Air pointer", "Verify it's you") { r ->
          asking = false
          if (r == DeviceAuth.Result.CANCELLED) finish() else allow()
        }
      }
    } else allowed = true
    val gyro = getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null
    setContent {
      val s by app.prefs.settings.collectAsState()
      PairUpTheme(s.theme) {
        if (allowed) {
          val air = remember { AirMouseState() }
          val state by app.conn.state.collectAsState()
          AirMouseSensor(enabled = gyro, state = air)
          Column(Modifier.fillMaxSize()) {
            Spacer(
              Modifier.weight(0.7f).fillMaxWidth()
                .clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Close") { finish() },
            )
            Column(
              Modifier.weight(1f).fillMaxWidth()
                .background(Jn.Black, RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                .navigationBarsPadding().padding(horizontal = 14.dp).padding(bottom = 14.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                  if (state !is LinkState.Online) statusText(state)
                  else if (gyro) "Hold the pad and move the phone" else "No gyroscope: use it as a touchpad",
                  Modifier.weight(1f), color = Jn.White, style = MaterialTheme.typography.bodyMedium,
                )
                IconButton(onClick = { finish() }) { Icon(Icons.Filled.Close, "Close", tint = Jn.White) }
              }
              Pad(Modifier.weight(1f).fillMaxWidth(), airMouseOn = gyro, airMouseState = air)
              MouseButtons()
            }
          }
        }
      }
    }
  }

  private var visible = false

  private fun allow() {
    allowed = true
    if (visible) connect()
  }

  private fun connect() {
    if (!started) {
      started = true
      App.instance.screenStarted()
    }
  }

  override fun onStart() {
    super.onStart()
    visible = true
    if (allowed) connect()
  }

  override fun onStop() {
    super.onStop()
    visible = false
    if (started) {
      started = false
      App.instance.screenStopped()
    }
    if (!asking) finish()
  }
}
