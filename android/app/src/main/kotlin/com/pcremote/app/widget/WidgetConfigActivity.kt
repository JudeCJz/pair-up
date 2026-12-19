package com.pcremote.app.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.pcremote.app.ui.Jn
import com.pcremote.app.ui.PcRemoteTheme

/**
 * Look options for the Power, Clipboard and PC status widgets: background, labels, which power
 * buttons. Opens when a widget is placed (older launchers) or from long-press, "Reconfigure".
 * The Speaker widget has no options on purpose: it already is the look the others follow.
 */
class WidgetConfigActivity : ComponentActivity() {
  private enum class Kind(val title: String, val fw: Int, val fh: Int) {
    POWER("Power widget", 250, 60),
    CLIPBOARD("Clipboard widget", 110, 60),
    STATS("PC status widget", 250, 110),
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val id = intent?.extras?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
      ?: AppWidgetManager.INVALID_APPWIDGET_ID
    if (id == AppWidgetManager.INVALID_APPWIDGET_ID) { finish(); return }
    // Backing out keeps the widget with its current look (never removes it).
    val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
    setResult(RESULT_OK, result)

    val kind = when (AppWidgetManager.getInstance(this).getAppWidgetInfo(id)?.provider?.className) {
      ClipboardWidget::class.java.name -> Kind.CLIPBOARD
      StatsWidget::class.java.name -> Kind.STATS
      PowerWidget::class.java.name -> Kind.POWER
      else -> { finish(); return }
    }
    val (wDp, hDp) = Widgets.sizeDp(this, id, kind.fw, kind.fh)

    enableEdgeToEdge()
    setContent {
      PcRemoteTheme {
        var look by remember { mutableStateOf(WidgetLook.load(this, id)) }
        Column(Modifier.fillMaxSize().background(Jn.Black).safeDrawingPadding().padding(16.dp)) {
          Text(kind.title, style = MaterialTheme.typography.titleLarge, color = Jn.White)
          Text("Long-press the widget later to change this again.", style = MaterialTheme.typography.bodySmall, color = Jn.Muted)
          Box(Modifier.height(16.dp))
          Preview(kind, look, wDp, hDp)
          Box(Modifier.height(20.dp))
          Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Group("BACKGROUND") {
              Pills(listOf("Solid", "Glass", "None"), look.bg) { look = look.copy(bg = it) }
            }
            if (kind != Kind.STATS) {
              Group("LABELS") {
                Pills(listOf("Auto", "On", "Off"), look.labels) { look = look.copy(labels = it) }
              }
            }
            if (kind == Kind.POWER) {
              Group("BUTTONS") {
                val names = listOf("Lock", "Screen", "Sleep", "Restart", "Power")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  names.forEachIndexed { i, name ->
                    val bit = 1 shl i
                    val on = look.powerButtons and bit != 0
                    Pill(name, on, Modifier.weight(1f)) {
                      val next = look.powerButtons xor bit
                      if (next != 0) look = look.copy(buttons = next) // at least one button stays
                    }
                  }
                }
              }
            }
          }
          Button(
            onClick = {
              WidgetLook.save(this@WidgetConfigActivity, id, look)
              Widgets.updateAll(this@WidgetConfigActivity)
              setResult(RESULT_OK, result)
              finish()
            },
            modifier = Modifier.fillMaxWidth().height(52.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Jn.Red, contentColor = Jn.White),
          ) { Text("APPLY", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp) }
        }
      }
    }
  }

  /** The real widget, built from the same RemoteViews as on the home screen, over a wallpaper-like backdrop. */
  @Composable
  private fun Preview(kind: Kind, look: WidgetLook, wDp: Int, hDp: Int) {
    val context = LocalContext.current
    val w = wDp.coerceIn(60, 340)
    val h = hDp.coerceIn(48, 220)
    Box(
      Modifier.fillMaxWidth().height((h + 40).dp)
        .background(Brush.linearGradient(listOf(Color(0xFF2B2F3A), Color(0xFF14161C))), RoundedCornerShape(20.dp)),
      contentAlignment = Alignment.Center,
    ) {
      AndroidView(
        factory = { FrameLayout(it) },
        update = { frame ->
          val rv = when (kind) {
            Kind.POWER -> PowerWidget.views(context, look, h, clicks = false)
            Kind.CLIPBOARD -> ClipboardWidget.views(context, look, h, clicks = false)
            Kind.STATS -> StatsWidget.views(context, look, w, h, clicks = false)
          }
          frame.removeAllViews()
          frame.addView(rv.apply(context, frame), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        },
        modifier = Modifier.size(w.dp, h.dp),
      )
    }
  }

  @Composable
  private fun Group(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(title, color = Jn.Muted, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 11.sp, letterSpacing = 1.5.sp)
      content()
    }
  }

  @Composable
  private fun Pills(options: List<String>, selected: Int, onPick: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      options.forEachIndexed { i, label -> Pill(label, i == selected, Modifier.weight(1f)) { onPick(i) } }
    }
  }

  @Composable
  private fun Pill(label: String, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
      modifier.height(40.dp).background(if (on) Jn.Red else Jn.Card, shape)
        .border(1.dp, if (on) Jn.Red else Jn.Border, shape).clickable(onClick = onClick),
      contentAlignment = Alignment.Center,
    ) {
      Text(label, color = if (on) Jn.White else Jn.Muted, fontSize = 12.sp, maxLines = 1)
    }
  }
}
